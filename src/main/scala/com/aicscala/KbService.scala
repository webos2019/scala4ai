package com.aicscala

import io.circe._
import io.circe.parser._
import io.circe.syntax._
import org.apache.pekko.actor.ActorSystem
import org.apache.pekko.stream.scaladsl.{Flow, Sink, Source}
import org.apache.pekko.util.ByteString

import scala.concurrent.{Await, Future}
import scala.concurrent.duration._
import scala.util.{Try, Success, Failure}

/** 知识库受控问答（对齐 Python 版 kb_qa）：
  * 只允许用检索到的内容回答，检索不到就明确说"不存在"。
  * 门控：G1 检索无结果 → 拒答；G2 最高分过低 → 拒答；否则走接地 prompt 问答。 */
class KbService(implicit system: ActorSystem) {
  import system.dispatcher
  private val llm = new LlmClient

  /** 同步问答：检索 → 门控 → 接地 prompt → LLM 流收集 → 单 JSON 响应 */
  def ask(sessionId: String, question: String): Future[Json] = {
    val results = KbStore.search(sessionId, question)
    val topScore = KbStore.topCosine(sessionId, question)

    if (results.isEmpty || topScore < 0.05) {
      Future.successful(Json.obj(
        "answer" -> Json.fromString("知识库中没有找到相关内容，无法回答这个问题。"),
        "grounded" -> Json.fromBoolean(false),
        "reason" -> Json.fromString(if (results.isEmpty) "知识库为空或检索无结果" else f"检索最高分 $topScore%.3f 低于阈值，证据不足"),
        "citations" -> Json.arr(),
        "topScore" -> Json.fromDoubleOrNull(topScore),
      ))
    } else {
      val evidence = results.zipWithIndex.map { case (c, i) =>
        s"[${i + 1}] ${c.text.take(300)}"
      }.mkString("\n\n")
      val groundedSystem =
        "你是知识库问答助手。规则：\n" +
        "1. 只能基于下面【证据】回答，证据不足就明确说「知识库中没有相关内容」。\n" +
        "2. 回答末尾必须用 [编号] 标注引用来源，没引用视为幻觉。\n" +
        "3. 不要使用证据之外的知识。\n\n" +
        s"【证据】\n$evidence"

      // 接地规则走 extraSystem（LlmClient 会拼进它自己的 system，避免两条 system 被上游拒绝）
      val init = (scala.collection.mutable.ArrayBuffer.empty[String],
                 scala.collection.mutable.ArrayBuffer.empty[String])
      val textFuture: Future[String] =
        llm.stream(Vector(Env.Msg("user", question)), Some(groundedSystem))
          .runFold(init) { (acc, line) =>
            val (content, reasoning) = acc
            parse(line).toOption.foreach { json =>
            val c = json.hcursor
            val tpe = c.downField("type").as[String].toOption.getOrElse("")
            // LlmClient 吐的 NDJSON：{"type":"text|reasoning","content":...}（content 在顶层）
            val txt = c.downField("content").as[String].toOption.filter(_.nonEmpty)
            tpe match {
              case "reasoning" => txt.foreach(reasoning += _)
              case "text"      => txt.foreach(content += _)
              case "error"     => c.downField("error").as[String].toOption.foreach(e => content += s"[上游错误] $e")
              case _          =>
            }
            }
            acc
          }
          .map { case (content, reasoning) =>
            if (content.nonEmpty) content.mkString else reasoning.mkString
          }

      textFuture.map { text =>
        val citations = results.map { c =>
          Json.obj(
            "docId" -> Json.fromString(c.docId),
            "docTitle" -> Json.fromString(c.docTitle),
            "chunkIndex" -> Json.fromInt(c.index),
            "text" -> Json.fromString(c.text.take(200)),
            "score" -> Json.fromDoubleOrNull(c.score),
          )
        }
        val cited = """\[(\d+)\]""".r.findAllIn(text).nonEmpty
        Json.obj(
          "answer" -> Json.fromString(text),
          "grounded" -> Json.fromBoolean(cited),
          "reason" -> Json.fromString(if (cited) "答案引用了知识库证据" else "答案未引用任何证据片段"),
          "citations" -> Json.arr(citations: _*),
          "topScore" -> Json.fromDoubleOrNull(topScore),
        )
      }.recover { case e =>
        Json.obj(
          "answer" -> Json.fromString(s"问答失败: ${e.getMessage}"),
          "grounded" -> Json.fromBoolean(false),
          "reason" -> Json.fromString("LLM 调用失败"),
          "citations" -> Json.arr(),
          "topScore" -> Json.fromDoubleOrNull(topScore),
        )
      }
    }
  }
}
