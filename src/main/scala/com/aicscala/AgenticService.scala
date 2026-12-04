package com.aicscala

import io.circe._
import io.circe.parser._
import io.circe.syntax._
import org.apache.pekko.actor.ActorSystem
import org.apache.pekko.stream.scaladsl.Source

import scala.concurrent.{Await, Future}
import scala.concurrent.duration._
import scala.util.Try

/** Agentic RAG（对齐 Python 版 agentic_rag）：
  * 规划 → 检索 → 评估 → 诊断式改写 → 多轮检索 → 生成。
  * 与 KbService（单次检索 + 严格拒答）互补：适合跨文档、多跳、需补证据的复杂问题。
  * 工具目前仅 kb。 */
class AgenticService(implicit system: ActorSystem) {
  import system.dispatcher
  private val llm = new LlmClient

  val MaxIterations = 3
  val DefaultTopK = 5

  private val AnalyzePrompt =
    """你是一个检索规划助手。分析用户问题并制定检索计划。
只输出一个 JSON 对象，不要 markdown 代码块，不要解释。

输出格式：
{"complexity": "simple|medium|complex", "sub_queries": ["子问题1","子问题2"], "recommended_tools": ["kb"], "initial_query": "首个检索查询"}

要求：
- simple：单跳事实问题，sub_queries 留空数组
- medium：需要两个角度的证据，sub_queries 给 1-2 个
- complex：多跳/跨文档，sub_queries 给 2-3 个，按检索顺序列出
- initial_query 用最适合检索的措辞，包含核心实体和关键词，不超过 60 字"""

  private val CritiquePrompt =
    """你是一个严格的检索质量评估助手。判断已收集的证据能否回答用户问题。
只输出一个 JSON 对象，不要 markdown 代码块，不要解释。

输出格式：
{"relevance_score": 0-10, "sufficiency_score": 0-10, "is_sufficient": true/false, "missing_aspects": ["缺失1"], "failure_reason": "词汇不匹配|查询太宽|查询太窄|角度偏差|无", "suggested_rewrite": "改写后的查询"}

评分标准：
- relevance_score：证据与问题的相关程度
- sufficiency_score：证据能否完整回答问题（严格判断，不能靠常识补全）
- is_sufficient：只有证据直接支撑答案的每一个要点时才为 true
- failure_reason：信息不足时选一个最贴近的原因，足够时填"无"
- suggested_rewrite：信息不足时给出针对性的新查询，足够时留空字符串"""

  private val GeneratePrompt =
    """你是一个严谨的知识库问答助手。只能使用【证据片段】中的内容回答。
只输出答案正文，不要复述证据编号清单，不要解释你在做什么。

铁律：
1. 每个事实性陈述都要在句末标注来源编号，如 [1] 或 [1][2]
2. 证据没覆盖的点直接说"知识库中没有相关信息"，不得用常识或推测补全
3. 如果证据不足以回答核心问题，明确说明缺什么
4. 不要编造证据编号"""

  private val AbstainAnswer = "知识库中没有足够的信息回答这个问题。"

  /** 从 LLM 输出稳健提取 JSON（剥 markdown 围栏） */
  private def extractJson(raw: String): Option[Json] = {
    val s = raw.trim
    val candidate = """(?s)```(?:json)?\s*(\{.*?\})\s*```""".r.findFirstIn(s) match {
      case Some(m) => m
      case None =>
        val start = s.indexOf('{')
        val end = s.lastIndexOf('}')
        if (start >= 0 && end > start) s.substring(start, end + 1) else s
    }
    parse(candidate).toOption
  }

  /** LLM JSON 调用（带重试） */
  private def llmJson(prompt: String, retries: Int = 0): Option[Json] = {
    val attempts = retries + 1
    var result: Option[Json] = None
    var n = 0
    while (n < attempts && result.isEmpty) {
      n += 1
      val raw = Await.result(llm.complete(Vector(Env.Msg("user",
        if (n > 1) prompt + "\n\n再次强调：只输出一个合法 JSON 对象，不要任何解释、前缀或代码块。" else prompt)), None), 60.seconds)
      result = extractJson(raw)
    }
    result
  }

  /** 核心循环：规划 → [检索 → 评估 → 改写]* → 生成 */
  private def runCore(sessionId: String, question: String, rounds: Int): (String, Vector[Json], Vector[Json], Int) = {
    val trajectory = scala.collection.mutable.ArrayBuffer.empty[Json]
    val collected = scala.collection.mutable.ArrayBuffer.empty[KbStore.Chunk]
    val emittedQueries = scala.collection.mutable.ArrayBuffer.empty[String]

    def emit(j: Json): Unit = trajectory += j

    // ── 节点 1：规划 ──
    val plan = llmJson(s"$AnalyzePrompt\n\n【用户问题】\n$question", retries = 2).getOrElse(Json.obj(
      "complexity" -> Json.fromString("medium"),
      "sub_queries" -> Json.arr(),
      "initial_query" -> Json.fromString(question),
    ))
    val currentQuery = plan.hcursor.downField("initial_query").as[String].toOption.filter(_.nonEmpty).getOrElse(question)
    val subQueries = plan.hcursor.downField("sub_queries").as[Vector[Json]].toOption
      .toList.flatMap(_.flatMap(_.hcursor.as[String].toOption))
    emit(Json.obj(
      "step" -> Json.fromString("planning"),
      "complexity" -> Json.fromString(plan.hcursor.downField("complexity").as[String].toOption.getOrElse("medium")),
      "initialQuery" -> Json.fromString(currentQuery),
      "subQueries" -> Json.arr(subQueries.map(Json.fromString): _*),
    ))

    // ── 节点 2-4：检索 / 评估 / 改写循环 ──
    var iteration = 0
    var sufficient = false
    var query = currentQuery

    while (iteration < rounds && !sufficient) {
      iteration += 1
      val queries = query +: subQueries
      // 多路检索合并（去重，取最高分）
      queries.foreach { q =>
        if (!emittedQueries.contains(q)) {
          emittedQueries += q
          KbStore.search(sessionId, q, topK = 3).foreach { c =>
            val exist = collected.find(_.chunkId == c.chunkId)
            if (exist.isEmpty) collected += c
            else if (c.score > exist.get.score) {
              val i = collected.indexWhere(_.chunkId == c.chunkId)
              collected(i) = c
            }
          }
        }
      }
      emit(Json.obj(
        "step" -> Json.fromString("retrieval"),
        "iteration" -> Json.fromInt(iteration),
        "queries" -> Json.arr(queries.map(Json.fromString): _*),
        "collectedCount" -> Json.fromInt(collected.size),
      ))

      // 评估
      val evidenceBlock = collected.zipWithIndex.map { case (c, i) =>
        s"[${i + 1}] 《${c.docTitle}》 第${c.index + 1}段\n${c.text.take(300)}"
      }.mkString("\n\n")
      val crit = llmJson(s"$CritiquePrompt\n\n【用户问题】\n$question\n\n【证据】\n$evidenceBlock").getOrElse(Json.obj(
        "is_sufficient" -> Json.fromBoolean(false),
      ))
      sufficient = crit.hcursor.downField("is_sufficient").as[Boolean].toOption.getOrElse(false)
      emit(Json.obj(
        "step" -> Json.fromString("critique"),
        "iteration" -> Json.fromInt(iteration),
        "relevanceScore" -> Json.fromInt(crit.hcursor.downField("relevance_score").as[Int].toOption.getOrElse(0)),
        "sufficiencyScore" -> Json.fromInt(crit.hcursor.downField("sufficiency_score").as[Int].toOption.getOrElse(0)),
        "isSufficient" -> Json.fromBoolean(sufficient),
        "suggestedRewrite" -> Json.fromString(crit.hcursor.downField("suggested_rewrite").as[String].toOption.getOrElse("")),
      ))

      if (!sufficient) {
        val suggested = crit.hcursor.downField("suggested_rewrite").as[String].toOption.getOrElse("").trim
        query = if (suggested.nonEmpty && suggested.length < 120) suggested
                else refineQuery(query, crit.hcursor.downField("failure_reason").as[String].toOption.getOrElse("无"))
      }
    }

    // ── 节点 5：生成 ──
    val answer = if (sufficient && collected.nonEmpty) {
      generate(collected, question)
    } else AbstainAnswer
    emit(Json.obj(
      "step" -> Json.fromString("generate"),
      "iterations" -> Json.fromInt(iteration),
    ))
    (answer, trajectory.toVector, citationsOf(collected), iteration)
  }

  /** 同步问答：完整轨迹 */
  def answer(sessionId: String, question: String, maxIterations: Int = MaxIterations): Future[Json] = {
    val t0 = System.currentTimeMillis()
    val f = Future {
      if (question.trim.isEmpty) ("", Vector.empty, Vector.empty, 0)
      else runCore(sessionId, question.trim, math.max(1, math.min(5, maxIterations)))
    }
    f.map { case (answer, traj, cites, iters) =>
      val cited = """\[(\d+)\]""".r.findAllIn(answer).nonEmpty
      Json.obj(
        "answer" -> Json.fromString(answer),
        "grounded" -> Json.fromBoolean(cited),
        "source" -> Json.fromString("agentic"),
        "reason" -> Json.fromString(if (answer.isEmpty) "证据不足，未生成答案" else if (cited) "答案引用了知识库证据" else "答案未引用证据"),
        "iterations" -> Json.fromInt(iters),
        "trajectory" -> Json.arr(traj: _*),
        "citations" -> Json.arr(cites: _*),
        "elapsedMs" -> Json.fromInt((System.currentTimeMillis() - t0).toInt),
      )
    }
  }

  /** 流式：先同步跑完收集轨迹，再逐行发 step + final */
  def stream(sessionId: String, question: String, maxIterations: Int = MaxIterations): Source[String, _] = {
    val t0 = System.currentTimeMillis()
    val (answer, traj, cites, iters) = if (question.trim.isEmpty) ("", Vector.empty, Vector.empty, 0)
                                       else runCore(sessionId, question.trim, math.max(1, math.min(5, maxIterations)))
    val cited = """\[(\d+)\]""".r.findAllIn(answer).nonEmpty
    val steps = traj.map(t => Protocol.ndjson(t))
    val finalLine = Protocol.ndjson(Json.obj(
      "type" -> Json.fromString("final"),
      "answer" -> Json.fromString(answer),
      "grounded" -> Json.fromBoolean(cited),
      "iterations" -> Json.fromInt(iters),
      "citations" -> Json.arr(cites: _*),
      "elapsedMs" -> Json.fromInt((System.currentTimeMillis() - t0).toInt),
    ))
    Source(steps :+ finalLine)
  }

  /** 诊断式改写查询 */
  private def refineQuery(query: String, reason: String): String = {
    val raw = Try(Await.result(llm.complete(Vector(Env.Msg("user",
      s"""改进一个检索查询。原查询检索效果不佳。只输出新的查询文本，不要引号或解释。

原查询：$query
失败原因：$reason""")), None), 30.seconds)).getOrElse("")
    val m = """```(?:json)?\s*(.+?)\s*```""".r.findFirstIn(raw).getOrElse(raw)
    m.trim match { case t if t.nonEmpty && t.length < 120 => t; case _ => query }
  }

  /** 接地生成 */
  private def generate(collected: scala.collection.mutable.ArrayBuffer[KbStore.Chunk], question: String): String = {
    val evidence = collected.zipWithIndex.map { case (c, i) =>
      s"[${i + 1}] 《${c.docTitle}》 第${c.index + 1}段\n${c.text.take(300)}"
    }.mkString("\n\n")
    Await.result(llm.complete(
      Vector(Env.Msg("user", s"$GeneratePrompt\n\n【用户问题】\n$question\n\n【证据片段】\n$evidence")),
      None), 60.seconds)
  }

  private def citationsOf(collected: scala.collection.mutable.ArrayBuffer[KbStore.Chunk]): Vector[Json] =
    collected.zipWithIndex.map { case (c, i) =>
      Json.obj(
        "index" -> Json.fromInt(i + 1),
        "docId" -> Json.fromString(c.docId),
        "docTitle" -> Json.fromString(c.docTitle),
        "chunkIndex" -> Json.fromInt(c.index),
        "text" -> Json.fromString(c.text.take(200)),
        "score" -> Json.fromDoubleOrNull(c.score),
      )
    }.toVector
}
