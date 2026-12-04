package com.aicscala

import io.circe._
import io.circe.parser._
import io.circe.syntax._
import scala.collection.mutable
import scala.io.Source
import java.io.File

/** 知识库存储：分块 + JSON 落盘 + 混合检索（向量 cosine + 关键词 BM25-lite，RRF 融合）
  * 对齐 Python 版：chunk_size=500, overlap=50, namespace = kb:{sessionId} */
object KbStore {
  val ChunkSize = 500
  val ChunkOverlap = 50
  val MaxResults = 5
  val RrfK = 60

  case class Chunk(
    chunkId: String,
    docId: String,
    docTitle: String,
    text: String,
    index: Int,
    score: Double = 0,
  ) {
    def toJson: Json = Json.obj(
      "chunkId" -> Json.fromString(chunkId),
      "docId" -> Json.fromString(docId),
      "docTitle" -> Json.fromString(docTitle),
      "text" -> Json.fromString(text),
      "index" -> Json.fromInt(index),
      "score" -> Json.fromDoubleOrNull(score),
    )
  }

  case class Document(
    docId: String,
    title: String,
    sourceType: String,
    charCount: Int,
    createdAt: String,
  ) {
    def toJson: Json = Json.obj(
      "docId" -> Json.fromString(docId),
      "title" -> Json.fromString(title),
      "sourceType" -> Json.fromString(sourceType),
      "charCount" -> Json.fromInt(charCount),
      "createdAt" -> Json.fromString(createdAt),
    )
  }

  private case class KbData(
    documents: mutable.LinkedHashMap[String, Document] = mutable.LinkedHashMap.empty,
    chunks: mutable.LinkedHashMap[String, Chunk] = mutable.LinkedHashMap.empty,
    vectors: mutable.LinkedHashMap[String, Array[Double]] = mutable.LinkedHashMap.empty,
  )

  private val stores = mutable.HashMap.empty[String, KbData]

  private def data(sessionId: String): KbData =
    stores.getOrElseUpdate(sessionId, loadFromDisk(sessionId))

  private def dir(): File = new File("D:/aiagten/new-agten/data/kb")

  private def loadFromDisk(sessionId: String): KbData = {
    val f = new File(dir(), s"$sessionId.json")
    val d = KbData()
    if (!f.isFile) return d
    try {
      parse(Source.fromFile(f, "UTF-8").mkString).toOption.foreach { root =>
        root.hcursor.downField("documents").as[Vector[Json]].toOption.foreach { arr =>
          arr.foreach { j =>
            val c = j.hcursor
            val doc = Document(
              c.downField("docId").as[String].getOrElse(""),
              c.downField("title").as[String].getOrElse(""),
              c.downField("sourceType").as[String].getOrElse("text"),
              c.downField("charCount").as[Int].getOrElse(0),
              c.downField("createdAt").as[String].getOrElse(""),
            )
            d.documents(doc.docId) = doc
          }
        }
        root.hcursor.downField("chunks").as[Vector[Json]].toOption.foreach { arr =>
          arr.foreach { j =>
            val c = j.hcursor
            val ch = Chunk(
              c.downField("chunkId").as[String].getOrElse(""),
              c.downField("docId").as[String].getOrElse(""),
              c.downField("docTitle").as[String].getOrElse(""),
              c.downField("text").as[String].getOrElse(""),
              c.downField("index").as[Int].getOrElse(0),
            )
            d.chunks(ch.chunkId) = ch
            d.vectors(ch.chunkId) = Embedding.embed(ch.text)
          }
        }
      }
    } catch { case _: Throwable => }
    d
  }

  private def saveToDisk(sessionId: String): Unit = {
    val d = stores(sessionId)
    val root = Json.obj(
      "documents" -> Json.arr(d.documents.values.map(_.toJson).toVector: _*),
      "chunks" -> Json.arr(d.chunks.values.map { c =>
        Json.obj(
          "chunkId" -> Json.fromString(c.chunkId),
          "docId" -> Json.fromString(c.docId),
          "docTitle" -> Json.fromString(c.docTitle),
          "text" -> Json.fromString(c.text),
          "index" -> Json.fromInt(c.index),
        )

      }.toVector: _*),
    )
    dir().mkdirs()
    val f = new File(dir(), s"$sessionId.json")
    val pw = new java.io.PrintWriter(f, "UTF-8")
    pw.write(root.noSpaces)
    pw.close()
  }

  /** 滑窗分块 */
  def chunkText(docId: String, title: String, text: String): Vector[Chunk] = {
    val chunks = mutable.ArrayBuffer.empty[Chunk]
    val clean = text.replaceAll("\\s+", " ").trim
    if (clean.isEmpty) return chunks.toVector
    var start = 0
    var idx = 0
    while (start < clean.length) {
      val end = math.min(start + ChunkSize, clean.length)
      chunks += Chunk(Env.newId(), docId, title, clean.substring(start, end), idx)
      idx += 1
      if (end >= clean.length) start = clean.length
      else start = end - ChunkOverlap
    }
    chunks.toVector
  }

  /** 上传文档：分块 + 向量化 + 落盘 */
  def upload(sessionId: String, title: String, text: String, sourceType: String): Document = {
    val d = data(sessionId)
    val docId = Env.newId()
    val now = java.time.LocalDateTime.now(java.time.ZoneId.of("Asia/Shanghai"))
      .format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
    val doc = Document(docId, title, sourceType, text.length, now)
    d.documents(docId) = doc
    chunkText(docId, title, text).foreach { c =>
      d.chunks(c.chunkId) = c
      d.vectors(c.chunkId) = Embedding.embed(c.text)
    }
    saveToDisk(sessionId)
    doc
  }

  def listDocuments(sessionId: String): Vector[Document] =
    data(sessionId).documents.values.toVector

  def getDocument(sessionId: String, docId: String): Option[Document] =
    data(sessionId).documents.get(docId)

  def deleteDocument(sessionId: String, docId: String): Boolean = {
    val d = data(sessionId)
    if (!d.documents.contains(docId)) false
    else {
      val removed = d.chunks.values.filter(_.docId == docId).map(_.chunkId).toSet
      removed.foreach { id => d.chunks.remove(id); d.vectors.remove(id) }
      d.documents.remove(docId)
      saveToDisk(sessionId)
      true
    }
  }

  def documentChunks(sessionId: String, docId: String): Vector[Chunk] =
    data(sessionId).chunks.values.filter(_.docId == docId).toVector

  /** 混合检索：向量 cosine + 关键词覆盖，RRF 按名次融合（对齐 Python 版默认 rrf 模式） */
  def search(sessionId: String, query: String, topK: Int = MaxResults): Vector[Chunk] = {
    val d = data(sessionId)
    if (d.chunks.isEmpty) return Vector.empty
    val qv = Embedding.embed(query)

    // 向量召回
    val vecRank = mutable.HashMap.empty[String, Int]
    d.vectors.toArray.sortBy { case (_, v) => -Embedding.cosine(qv, v) }
      .take(math.max(topK * 3, 10)).zipWithIndex.foreach { case ((id, _), r) => vecRank(id) = r }

    // 关键词召回（BM25-lite：词覆盖率）
    val queryTokens = tokenize(query)
    val kwRank = mutable.HashMap.empty[String, Int]
    if (queryTokens.nonEmpty) {
      val scored = d.chunks.toArray.map { case (id, c) =>
        val ct = tokenize(c.text)
        val hit = queryTokens.count(ct.contains)
        (id, if (ct.isEmpty) 0.0 else hit.toDouble / math.max(ct.size, 1))
      }.sortBy { case (_, s) => -s }.take(math.max(topK * 3, 10))
      scored.zipWithIndex.foreach { case ((id, _), r) => kwRank(id) = r }
    }

    // RRF 融合：score = Σ 1/(k + rank)
    val fused = mutable.HashMap.empty[String, Double]
    vecRank.foreach { case (id, r) => fused(id) = fused.getOrElse(id, 0.0) + 1.0 / (RrfK + r) }
    kwRank.foreach { case (id, r) => fused(id) = fused.getOrElse(id, 0.0) + 1.0 / (RrfK + r) }

    fused.toArray.sortBy { case (_, s) => -s }.map { case (id, s) =>
      d.chunks(id).copy(score = s)
    }.take(topK).toVector
  }

  private def tokenize(text: String): Set[String] = {
    val s = text.toLowerCase
    val zh = """[\u4e00-\u9fff]""".r
    val zhChars = zh.findAllIn(s).toSet
    val zhBigrams = zhChars.toArray.sliding(2).map(_.mkString).toSet
    val enWords = """[a-z0-9]+""".r.findAllIn(s).toSet
    zhChars ++ zhBigrams ++ enWords
  }

  /** 查询的最高余弦相似度（门控用，尺度 0~1） */
  def topCosine(sessionId: String, query: String): Double = {
    val d = data(sessionId)
    if (d.chunks.isEmpty) 0.0
    else {
      val qv = Embedding.embed(query)
      d.vectors.values.map(v => Embedding.cosine(qv, v)).foldLeft(0.0)(math.max)
    }
  }

  def stats(sessionId: String): Json = {
    val d = data(sessionId)
    Json.obj(
      "sessionId" -> Json.fromString(sessionId),
      "documentCount" -> Json.fromInt(d.documents.size),
      "chunkCount" -> Json.fromInt(d.chunks.size),
    )
  }
}
