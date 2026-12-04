package com.aicscala

import java.util.UUID

/** 请求/响应结构与轻量工具实现 */
object Env {

  final case class Msg(role: String, content: String)

  /** 把前端消息转成 OpenAI 消息：保留 user/assistant/system，忽略 files/structured 附件细节 */
  def toOpenAI(msgs: Vector[Msg]): Vector[Msg] = msgs.filter(m => Set("user", "assistant", "system").contains(m.role))

  def lastUserText(msgs: Vector[Msg]): String =
    msgs.filter(_.role == "user").lastOption.map(_.content).getOrElse("")

  def newId(): String = {
    val ts = System.currentTimeMillis()
    s"$ts-${UUID.randomUUID().toString.replace("-", "").substring(0, 12)}"
  }
}

/** 两个本地工具：计算器 / 日期时间，第一版用关键词触发，不依赖模型 tool_calls 解析 */
object Tools {
  import Env.Msg

  final case class ToolOutcome(call: Option[io.circe.Json], result: Option[io.circe.Json], extraSystem: Option[String])

  private val calcRe = """(?i)(?:计算|算一下|等于多少|calculate|calc)?\s*([0-9\.\+\-\*\(\)\/\s]{3,})""".r

  def evaluate(text: String): ToolOutcome = {
    val lower = text.toLowerCase
    // 日期/时间
    if (Seq("几点", "现在的时间", "今天几号", "日期", "星期几", "what time", "current date").exists(lower.contains)) {
      val now = java.time.LocalDateTime.now(java.time.ZoneId.of("Asia/Shanghai"))
      val fmt = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
      val result = now.format(fmt) + " (Asia/Shanghai)"
      val id = Env.newId()
      ToolOutcome(
        Some(Protocol.toolCall(id, "datetime", io.circe.Json.obj("timezone" -> io.circe.Json.fromString("Asia/Shanghai")))),
        Some(Protocol.toolResult(id, "datetime", result)),
        Some(s"用户询问当前时间或日期。工具已返回准确结果：$result。请直接依据该结果回答，不要再推测时间。")
      )
    } else {
      // 计算器：从文本中提取算式并做安全四则运算
      val expr = calcRe.findFirstMatchIn(text).map(m => m.group(1).trim).filter(_.nonEmpty)
      expr.flatMap(e => SafeCalc.eval(e).toOption) match {
        case Some(value) =>
          val id = Env.newId()
          val args = io.circe.Json.obj("expression" -> io.circe.Json.fromString(expr.get))
          ToolOutcome(
            Some(Protocol.toolCall(id, "calculator", args)),
            Some(Protocol.toolResult(id, "calculator", value.toString)),
            Some(s"用户需要做计算。工具已算出结果：${expr.get} = $value。请直接给出该结果。")
          )
        case None => ToolOutcome(None, None, None)
      }
    }
  }

  /** 仅支持 + - * / () 和小数的安全计算器（递归下降，不用 eval） */
  object SafeCalc {
    def eval(input: String): Either[String, Double] = {
      val cleaned = input.replaceAll("\\s+", "")
      if (!cleaned.matches("[0-9\\.\\+\\-\\*/\\(\\)]+")) Left("invalid expression")
      else {
        var pos = 0
        def peek: Option[Char] = cleaned.lift(pos)
        def eat(c: Char): Boolean = if (cleaned.lift(pos).contains(c)) { pos += 1; true } else false
        def expr(): Double = {
          var v = term()
          var go = true
          while (go) peek match {
            case Some('+') => eat('+'); v += term()
            case Some('-') => eat('-'); v -= term()
            case _ => go = false
          }
          v
        }
        def term(): Double = {
          var v = factor()
          var go = true
          while (go) peek match {
            case Some('*') => eat('*'); v *= factor()
            case Some('/') => eat('/'); val d = factor(); v = if (d == 0) Double.NaN else v / d
            case _ => go = false
          }
          v
        }
        def factor(): Double = {
          var sign = 1.0
          while (eat('-')) sign = -sign
          if (eat('+')) factor() * sign
          else if (eat('(')) { val v = expr(); eat(')'); v * sign }
          else {
            val start = pos
            while (cleaned.lift(pos).exists(c => c.isDigit || c == '.')) pos += 1
            if (start == pos) Double.NaN
            else cleaned.substring(start, pos).toDouble * sign
          }
        }
        val v = expr()
        if (pos != cleaned.length || v.isNaN || v.isInfinity) Left("invalid expression") else Right(v)
      }
    }
  }
}
