package com.aicscala

import scala.collection.mutable

/** 离线哈希向量（对齐 Python 版 hash 模式：字符级 n-gram 哈希，零依赖零网络）
  * - 中文友好：逐字 + 双字组
  * - 固定 512 维，L2 归一化，兼容 cosine 相似度
  * - 无状态：不需要训练/下载模型
  */
object Embedding {
  val Dim = 512

  /** 字符 n-gram 特征：unigram + bigram（中文逐字切分） */
  private def ngrams(text: String): Iterator[String] = {
    val chars = text.iterator.filterNot(c => c == ' ' || c == '\n' || c == '\r' || c == '\t')
    val uni = new mutable.ArrayBuffer[String]
    val bi = new mutable.ArrayBuffer[String]
    var prev: Char = 0.toChar
    var first = true
    while (chars.hasNext) {
      val c = chars.next()
      uni += c.toString
      if (!first) bi += prev.toString + c
      prev = c
      first = false
    }
    uni.iterator ++ bi.iterator
  }

  /** 文本 → 512 维向量（HashingVectorizer 式：模运算 + 符号位） */
  def embed(text: String): Array[Double] = {
    val v = new Array[Double](Dim)
    ngrams(text).foreach { g =>
        val h = hash(g)
        val idx = (h % Dim).toInt.abs
        val sign = if (h < 0) -1.0 else 1.0
        v(idx) += sign
    }
    // L2 归一化
    var norm = 0.0
    var i = 0
    while (i < Dim) { norm += v(i) * v(i); i += 1 }
    norm = math.sqrt(norm)
    if (norm > 0) {
      i = 0
      while (i < Dim) { v(i) = v(i) / norm; i += 1 }
    }
    v
  }

  private def hash(s: String): Int = {
    var h = 0
    s.foreach(c => h = 31 * h + c.toInt)
    h
  }

  /** cosine 相似度 */
  def cosine(a: Array[Double], b: Array[Double]): Double = {
    var dot = 0.0
    var na = 0.0
    var nb = 0.0
    var i = 0
    while (i < Dim) {
      dot += a(i) * b(i)
      na += a(i) * a(i)
      nb += b(i) * b(i)
      i += 1
    }
    if (na == 0 || nb == 0) 0.0 else dot / (math.sqrt(na) * math.sqrt(nb))
  }
}
