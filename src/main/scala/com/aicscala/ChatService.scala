package com.aicscala

import io.circe._
import io.circe.parser._
import io.circe.syntax._
import org.apache.pekko.actor.ActorSystem
import org.apache.pekko.http.scaladsl.model.{ContentTypes, ContentType, HttpEntity, HttpResponse, MediaType}
import org.apache.pekko.http.scaladsl.model.headers.RawHeader
import org.apache.pekko.stream.scaladsl.Source
import org.apache.pekko.util.ByteString

import scala.concurrent.Future

/** 聊天编排：工具预检测 → 流式模型调用 → NDJSON 响应 */
class ChatService(implicit system: ActorSystem) {
  import system.dispatcher
  private val llm = new LlmClient

  def parseMessages(body: Json): Either[String, Vector[Env.Msg]] = {
    val cursor = body.hcursor
    cursor.downField("messages").as[Vector[Json]] match {
      case Left(_) => Left("messages 必须为非空数组")
      case Right(arr) if arr.isEmpty => Left("messages 必须为非空数组")
      case Right(arr) =>
        val msgs = arr.map { j =>
          val c = j.hcursor
          val role = c.downField("role").as[String].getOrElse("user")
          val content = c.downField("content").as[String].getOrElse("")
          Env.Msg(role, content)
        }
        if (msgs.exists(m => !Set("user", "assistant", "system").contains(m.role))) Left("消息 role 无效")
        else Right(msgs)
    }
  }

  def streamResponse(body: Json, clientIp: String): HttpResponse = {
    parseMessages(body) match {
      case Left(err) => HttpResponse(status = org.apache.pekko.http.scaladsl.model.StatusCodes.BadRequest,
        entity = HttpEntity(ContentTypes.`application/json`, Json.obj("error" -> Json.fromString(err)).noSpaces))
      case Right(msgs) =>
        val sessionId = body.hcursor.downField("sessionId").as[String].getOrElse("")
        val convId = body.hcursor.downField("conversationId").as[String].getOrElse("")
        val createConv = body.hcursor.downField("createConversation").as[Boolean].getOrElse(false)
        val userText = Env.lastUserText(msgs)

        // 会话归属（服务端校验，不存在则新建）
        val targetConvId =
          if (sessionId.nonEmpty) {
            val conv =
              if (createConv || convId.isEmpty || ConversationStore.get(sessionId, convId).isEmpty) {
                val title = if (userText.nonEmpty) userText.take(40) else "新对话"
                ConversationStore.create(sessionId, title)._1
              } else ConversationStore.get(sessionId, convId).get
            if (createConv) ConversationStore.select(sessionId, conv.id)
            else ConversationStore.select(sessionId, conv.id)
            ConversationStore.touch(sessionId, conv.id)
            conv.id
          } else ""

        // 工具预检测（本地确定性执行，不依赖模型 tool_calls）
        val tool = Tools.evaluate(userText)
        val openaiMsgs = Env.toOpenAI(msgs)

        // 收集最终文本以便写入会话记忆
        val collected = new StringBuilder

        val headEvents: List[String] =
          List(Protocol.ndjson(Protocol.start(Env.newId()))) ++
            tool.call.toList.map(Protocol.ndjson) ++
            tool.result.toList.map(Protocol.ndjson)

        val tailEvents: List[String] = List(Protocol.ndjson(Protocol.done))

        val source: Source[ByteString, _] =
          Source.fromIterator(() => headEvents.iterator)
            .map(ByteString(_))
            .concat(
              llm.stream(openaiMsgs, tool.extraSystem)
                .map { line =>
                  // 收集 text chunk 的 content 用于落盘
                  parse(line).toOption.foreach { j =>
                    if (j.hcursor.downField("type").as[String].toOption.contains("text")) {
                      j.hcursor.downField("content").as[String].toOption.foreach(collected.append)
                    }
                  }
                  ByteString(line)
                }
            )
            .concat(Source.fromIterator(() => tailEvents.iterator).map(ByteString(_)))
            .alsoTo(org.apache.pekko.stream.scaladsl.Sink.onComplete { _ =>
              if (sessionId.nonEmpty && targetConvId.nonEmpty && collected.nonEmpty) {
                ConversationStore.append(sessionId, targetConvId, "user", userText)
                ConversationStore.append(sessionId, targetConvId, "assistant", collected.toString())
              }
            })

        HttpResponse(
          status = org.apache.pekko.http.scaladsl.model.StatusCodes.OK,
          headers = List(
            RawHeader("Cache-Control", "no-cache"),
            RawHeader("Connection", "keep-alive"),
            RawHeader("X-Accel-Buffering", "no"),
          ),
          entity = HttpEntity(ContentType(MediaType.customBinary("application", "x-ndjson", MediaType.Compressible, Nil, Map.empty, false)), source)
        )
    }
  }
}
