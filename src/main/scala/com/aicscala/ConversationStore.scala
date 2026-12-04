package com.aicscala

import io.circe._
import io.circe.parser._
import io.circe.syntax._
import java.io.File
import java.time.Instant
import scala.collection.mutable
import scala.io.Source

/** 多会话存储（内存缓存 + JSON 落盘，重启不丢数据） */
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

  private def dataDir(): File = new File("D:/aiagten/new-agten/data/conversations")
  private def file(sessionId: String): File = new File(dataDir(), s"$sessionId.json")

  private def now: String = Instant.now().toString

  /** 懒加载：文件存在则读入内存 */
  def getOrCreate(sessionId: String): Registry =
    registries.getOrElseUpdate(sessionId, load(sessionId))

  private def load(sessionId: String): Registry = {
    val reg = Registry(sessionId, mutable.LinkedHashMap.empty, "")
    val f = file(sessionId)
    if (!f.isFile) return reg
    try {
      parse(Source.fromFile(f, "UTF-8").mkString).toOption.foreach { root =>
        val c = root.hcursor
        reg.selected = c.downField("selected").as[String].toOption.filter(_.nonEmpty).getOrElse("")
        c.downField("conversations").as[Vector[Json]].toOption.foreach { arr =>
          arr.foreach { j =>
            val h = j.hcursor
            val msgs = mutable.ArrayBuffer.empty[StoredMsg]
            h.downField("messages").as[Vector[Json]].toOption.foreach { mArr =>
              mArr.foreach { m =>
                val mh = m.hcursor
                msgs += StoredMsg(
                  mh.downField("id").as[String].getOrElse(""),
                  mh.downField("role").as[String].getOrElse("user"),
                  mh.downField("text").as[String].getOrElse(""),
                  mh.downField("createdAt").as[String].getOrElse(""),
                )
              }
            }
            reg.convs(h.downField("id").as[String].getOrElse("")) = Conv(
              h.downField("id").as[String].getOrElse(""),
              h.downField("title").as[String].getOrElse("新对话"),
              h.downField("lastActiveAt").as[String].getOrElse(""),
              msgs,
            )
          }
        }
      }
    } catch { case _: Throwable => }
    reg
  }

  /** Write-Through 落盘（每次变更后调用） */
  private def save(sessionId: String): Unit = {
    registries.get(sessionId) match {
      case None => return
      case Some(reg) =>
        val root = Json.obj(
          "sessionId" -> Json.fromString(sessionId),
          "selected" -> Json.fromString(reg.selected),
          "conversations" -> Json.arr(reg.convs.values.map { c =>
            Json.obj(
              "id" -> Json.fromString(c.id),
              "title" -> Json.fromString(c.title),
              "lastActiveAt" -> Json.fromString(c.lastActiveAt),
              "messages" -> Json.arr(c.messages.map(m => Json.obj(
                "id" -> Json.fromString(m.id), "role" -> Json.fromString(m.role),
                "text" -> Json.fromString(m.text), "createdAt" -> Json.fromString(m.createdAt),
              )): _*),
            )
          }.toVector: _*),
        )
        dataDir().mkdirs()
        val pw = new java.io.PrintWriter(file(sessionId), "UTF-8")
        pw.write(root.noSpaces)
        pw.close()
    }
  }

  def create(sessionId: String, title: String): (Conv, Registry) = {
    val reg = getOrCreate(sessionId)
    val id = Env.newId()
    val conv = Conv(id, if (title.nonEmpty) title else "新对话", now, mutable.ArrayBuffer.empty)
    reg.convs.put(id, conv)
    reg.selected = id
    save(sessionId)
    (conv, reg)
  }

  def get(sessionId: String, convId: String): Option[Conv] =
    registries.get(sessionId).flatMap(_.convs.get(convId))

  def rename(sessionId: String, convId: String, title: String): Unit =
    updateConv(sessionId, convId)(c => c.copy(title = title, lastActiveAt = now))

  def select(sessionId: String, convId: String): Boolean = registries.get(sessionId) match {
    case Some(reg) if reg.convs.contains(convId) => reg.selected = convId; save(sessionId); true
    case _ => false
  }

  def touch(sessionId: String, convId: String): Unit =
    updateConv(sessionId, convId)(c => c.copy(lastActiveAt = now))

  def updateConv(sessionId: String, convId: String)(f: Conv => Conv): Unit =
    registries.get(sessionId).flatMap(_.convs.get(convId)).foreach { c =>
      registries(sessionId).convs.update(convId, f(c))
      save(sessionId)
    }

  def delete(sessionId: String, convId: String): Unit = {
    registries.get(sessionId).foreach { reg =>
      reg.convs.remove(convId)
      if (reg.selected == convId) reg.selected = ""
      save(sessionId)
    }
  }

  def append(sessionId: String, convId: String, role: String, text: String): Unit =
    updateConv(sessionId, convId) { c =>
      c.copy(messages = c.messages :+ StoredMsg(Env.newId(), role, text, now), lastActiveAt = now)
    }

  def hydration(sessionId: String, convId: String): Json = get(sessionId, convId) match {
    case None => Json.obj("conversationId" -> Json.fromString(convId), "messages" -> Json.arr(), "summary" -> Json.fromString(""), "pinnedDecisions" -> Json.arr(), "restored" -> Json.fromBoolean(false))
    case Some(c) => Json.obj(
      "conversationId" -> Json.fromString(c.id),
      "title" -> Json.fromString(c.title),
      "threadId" -> Json.fromString(c.id),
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
