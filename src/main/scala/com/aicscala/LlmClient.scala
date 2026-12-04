package com.aicscala

import org.apache.pekko.actor.ActorSystem
import org.apache.pekko.http.scaladsl.Http
import org.apache.pekko.http.scaladsl.model._
import org.apache.pekko.http.scaladsl.model.headers.{Authorization, OAuth2BearerToken}
import org.apache.pekko.stream.scaladsl.{Flow, Source}
import org.apache.pekko.util.ByteString
import io.circe._
import io.circe.parser._
import io.circe.syntax._

import scala.concurrent.Future

/** OpenAI 兼容 SSE 客户端 — 把上游 SSE 转成 NDJSON chunk 字符串 */
class LlmClient(implicit system: ActorSystem) {
  import system.dispatcher

  private val http = Http()

  /** 同步收集完整文本（JSON 节点/生成节点用；content 优先，reasoning 兜底） */
  def complete(messages: Vector[Env.Msg], extraSystem: Option[String]): Future[String] = {
    val init = (scala.collection.mutable.ArrayBuffer.empty[String],
               scala.collection.mutable.ArrayBuffer.empty[String])
    stream(messages, extraSystem)
      .runFold(init) { (acc, line) =>
        val (content, reasoning) = acc
        parse(line).toOption.foreach { json =>
        val c = json.hcursor
        val tpe = c.downField("type").as[String].toOption.getOrElse("")
        c.downField("content").as[String].toOption.filter(_.nonEmpty).foreach { t =>
          if (tpe == "reasoning") reasoning += t else content += t
        }
        }
        acc
      }
      .map { case (content, reasoning) =>
        if (content.nonEmpty) content.mkString else reasoning.mkString
      }
  }

  /** 调用 /chat/completions，返回 NDJSON 行（不含 start / done，由外层补） */
  def stream(messages: Vector[Env.Msg], extraSystem: Option[String]): Source[String, _] = {
    val systemPrompt =
      "你是 Code Assistant，一个简洁、准确的代码与通用问题助手。使用中文回答，Markdown 格式。\n" +
      extraSystem.getOrElse("")

    val msgsJson = Vector(Json.obj("role" -> Json.fromString("system"), "content" -> Json.fromString(systemPrompt))) ++
      messages.map(m => Json.obj("role" -> Json.fromString(m.role), "content" -> Json.fromString(m.content)))

    val body = Json.obj(
      "model" -> Json.fromString(Config.model),
      "messages" -> Json.arr(msgsJson: _*),
      "temperature" -> Json.fromDoubleOrNull(0.1),
      "max_tokens" -> Json.fromInt(32768),
      "stream" -> Json.fromBoolean(true),
      "stream_options" -> Json.obj("include_usage" -> Json.fromBoolean(true)),
    )

    val request = HttpRequest(
      method = HttpMethods.POST,
      uri = Config.apiBase + "/chat/completions",
      headers = List(Authorization(OAuth2BearerToken(Config.apiKey))),
      entity = HttpEntity(ContentTypes.`application/json`, body.noSpaces)
    )

    Source.future(http.singleRequest(request)).flatMapConcat { response =>
      if (!response.status.isSuccess()) {
        Source.future(response.entity.toStrict(scala.concurrent.duration.Duration(10, "seconds")).map { strict =>
          Protocol.ndjson(Protocol.error(s"模型服务返回 ${response.status.intValue()}: ${strict.data.utf8String.take(500)}"))
        })
      } else {
        var promptTokens = 0
        var completionTokens = 0
        var totalTokens = 0
        var cachedTokens = 0
        var calls = 0

        response.entity.dataBytes
          .via(org.apache.pekko.stream.scaladsl.Framing.delimiter(ByteString("\n"), maximumFrameLength = 1 << 20, allowTruncation = true))
          .map(_.utf8String)
          .mapConcat { line =>
            val trimmed = line.trim
            if (!trimmed.startsWith("data:")) Nil
            else {
              val data = trimmed.stripPrefix("data:").trim
              if (data == "[DONE]") Nil
              else parse(data).toOption.toList.flatMap { json =>
                val events = scala.collection.mutable.ListBuffer[String]()
                val choice = json.hcursor.downField("choices").as[Vector[Json]].toOption.flatMap(_.headOption)

                // 文本增量
                choice.foreach(_.hcursor.downField("delta").downField("content")
                  .as[String].toOption.filter(_.nonEmpty).foreach { c =>
                    events += Protocol.ndjson(Protocol.text(c))
                  })

                // 推理增量（Xing 等 reasoning 模型）
                choice.foreach(_.hcursor.downField("delta").downField("reasoning_content")
                  .as[String].toOption.filter(_.nonEmpty).foreach { c =>
                    events += Protocol.ndjson(Protocol.reasoning(c))
                  })

                // usage（最后一帧）
                json.hcursor.downField("usage").as[Json].toOption.foreach { u =>
                  val cur = u.hcursor
                  promptTokens = cur.downField("prompt_tokens").as[Int].getOrElse(0)
                  completionTokens = cur.downField("completion_tokens").as[Int].getOrElse(0)
                  totalTokens = cur.downField("total_tokens").as[Int].getOrElse(promptTokens + completionTokens)
                  cachedTokens = cur.downField("prompt_tokens_details").downField("cached_tokens").as[Int].getOrElse(0)
                  calls = 1
                  events += Protocol.ndjson(
                    Protocol.usage(promptTokens, completionTokens, totalTokens, cachedTokens, calls, Config.contextWindow)
                  )
                }

                events.toList
              }
            }
          }
      }
    }
  }
}
