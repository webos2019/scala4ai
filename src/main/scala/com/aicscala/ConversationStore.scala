package com.aicscala

import io.circe._
import io.circe.syntax._
import java.time.Instant
import scala.collection.mutable

/** 轻量多会话存储（内存版，接口与 Python 版一致，刷新页面会重建注册表） */
object ConversationStore {
  final case class StoredMsg(id: String, role: String, text: String, createdAt: String)
  final case class Conv(id: String, title: String, lastActiveAt: String, messages: mutable.ArrayBuffer[StoredMsg]) {
    def hasMessages: Boolean = messages.nonEmpty
    def dto: Json = Json.obj(
      "conversationId" -> Json.fromString(id),
      "title" -> Json.fromString(title),
      "lastActiveAt" -> Json.fromString(lastActiveAt),
      "hasMessages" -> Json.fromBoolean(hasMessages),
    )
  }
  final case class Registry(sessionId: String, convs: mutable.LinkedHashMap[String, Conv], var selected: String) {
    def dto: Json = Json.obj(
      "sessionId" -> Json.fromString(sessionId),
      "selectedConversationId" -> Json.fromString(selected),
      "conversations" -> Json.arr(convs.values.toVector.sortBy(_.lastActiveAt).reverse.map(_.dto): _*),
    )
  }

  private val registries = mutable.Map.empty[String, Registry]

  private def now: String = Instant.now().toString

  def getOrCreate(sessionId: String): Registry = registries.getOrElseUpdate(sessionId, Registry(sessionId, mutable.LinkedHashMap.empty, ""))

  def create(sessionId: String, title: String): (Conv, Registry) = {
    val reg = getOrCreate(sessionId)
    val id = Env.newId()
    val conv = Conv(id, if (title.nonEmpty) title else "新对话", now, mutable.ArrayBuffer.empty)
    reg.convs.put(id, conv)
    reg.selected = id
    (conv, reg)
  }

  def get(sessionId: String, convId: String): Option[Conv] = registries.get(sessionId).flatMap(_.convs.get(convId))

  def rename(sessionId: String, convId: String, title: String): Unit =
    registries.get(sessionId).flatMap(_.convs.get(convId)).foreach { c =>
      regConvs(sessionId).update(convId, c.copy(title = title, lastActiveAt = now))
    }

  private def regConvs(sessionId: String): mutable.LinkedHashMap[String, Conv] = getOrCreate(sessionId).convs

  def select(sessionId: String, convId: String): Boolean = registries.get(sessionId) match {
    case Some(reg) if reg.convs.contains(convId) => reg.selected = convId; true
    case _ => false
  }

  def touch(sessionId: String, convId: String): Unit =
    registries.get(sessionId).flatMap(_.convs.get(convId)).foreach { c =>
      regConvs(sessionId).update(convId, c.copy(lastActiveAt = now))
    }

  def updateConv(sessionId: String, convId: String)(f: Conv => Conv): Unit =
    registries.get(sessionId).flatMap(_.convs.get(convId)).foreach { c =>
      regConvs(sessionId).update(convId, f(c))
    }

  def delete(sessionId: String, convId: String): Unit = {
    registries.get(sessionId).foreach { reg =>
      reg.convs.remove(convId)
      if (reg.selected == convId) reg.selected = ""
    }
  }

  def append(sessionId: String, convId: String, role: String, text: String): Unit =
    updateConv(sessionId, convId) { c =>
      c.copy(messages = c.messages :+ StoredMsg(Env.newId(), role, text, now), lastActiveAt = now)
    }

  def hydration(sessionId: String, convId: String): Json = get(sessionId, convId) match {
    case None => Json.obj("conversationId" -> Json.fromString(convId), "messages" -> Json.arr(), "summary" -> Json.fromString(""), "pinnedDecisions" -> Json.arr(), "restored" -> Json.fromBoolean(false))
    case Some(c) => Json.obj(
      "conversationId" -> Json.fromString(convId),
      "title" -> Json.fromString(c.title),
      "threadId" -> Json.fromString(convId),
      "messages" -> Json.arr(c.messages.map(m => Json.obj(
        "id" -> Json.fromString(m.id), "role" -> Json.fromString(m.role),
        "text" -> Json.fromString(m.text), "createdAt" -> Json.fromString(m.createdAt),
      )): _*),
      "summary" -> Json.fromString(""),
      "pinnedDecisions" -> Json.arr(),
      "restored" -> Json.fromBoolean(c.messages.nonEmpty),
    )
  }
}
