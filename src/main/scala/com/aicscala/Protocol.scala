package com.aicscala

import io.circe._
import io.circe.syntax._

/** 与 Python 版 stream/protocol.py 完全一致的 NDJSON chunk 定义 */
object Protocol {
  private def obj(fields: (String, Json)*): Json = Json.obj(fields: _*)

  def start(messageId: String): Json = obj("type" -> Json.fromString("start"), "messageId" -> Json.fromString(messageId))

  def text(content: String): Json = obj("type" -> Json.fromString("text"), "content" -> Json.fromString(content))

  def reasoning(content: String): Json = obj("type" -> Json.fromString("reasoning"), "content" -> Json.fromString(content))

  def toolCall(id: String, name: String, args: Json): Json = obj(
    "type" -> Json.fromString("tool_call"),
    "toolCallId" -> Json.fromString(id),
    "toolName" -> Json.fromString(name),
    "toolArgs" -> args,
  )

  def toolResult(id: String, name: String, result: String, valid: Boolean = true): Json = obj(
    "type" -> Json.fromString("tool_result"),
    "toolCallId" -> Json.fromString(id),
    "toolName" -> Json.fromString(name),
    "toolResult" -> Json.fromString(result),
    "isValid" -> Json.fromBoolean(valid),
    "isAuthoritative" -> Json.fromBoolean(false),
  )

  def usage(prompt: Int, completion: Int, total: Int, cached: Int, calls: Int, window: Int): Json = obj(
    "type" -> Json.fromString("usage"),
    "promptTokens" -> Json.fromInt(prompt),
    "completionTokens" -> Json.fromInt(completion),
    "totalTokens" -> Json.fromInt(total),
    "cachedTokens" -> Json.fromInt(cached),
    "calls" -> Json.fromInt(calls),
    "contextWindow" -> Json.fromInt(window),
  )

  def error(message: String): Json = obj("type" -> Json.fromString("error"), "error" -> Json.fromString(message))

  def done: Json = obj("type" -> Json.fromString("done"))

  def ndjson(j: Json): String = j.noSpaces + "\n"
}
