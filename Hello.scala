import java.io.{BufferedReader, File, InputStreamReader, PrintWriter, OutputStreamWriter}
import java.net.HttpURLConnection
import java.net.URL
import scala.io.Source

/** 极简 Scala demo：调用 OpenAI 兼容接口，流式打印模型回复。
  * 零外部依赖，只用 JDK + scala-library。 */
object Hello {

  /** 读 .env（优先本目录，其次原 Python 项目） */
  def readEnv: Map[String, String] = {
    val paths = List("D:/aicscala/.env", "D:/aiagten/new-agten/.env")
    paths.flatMap { p =>
      val f = new File(p)
      if (!f.isFile) Nil
      else try {
        List(Source.fromFile(f, "UTF-8").getLines()
          .filter(l => l.contains("=") && !l.trim.startsWith("#"))
          .map { l =>
            val i = l.indexOf('=')
            l.substring(0, i).trim -> l.substring(i + 1).trim
          }.toMap)
      } catch { case _: Throwable => Nil }
    }.reduceLeft(_ ++ _)
  }

  def env(k: String, default: String): String =
    sys.env.getOrElse(k, readEnv.getOrElse(k, default))

  /** 从 SSE 行里提取 delta 的增量文本（content / reasoning_content） */
  def extractDelta(line: String): String =
    List("\"content\":\"", "\"reasoning_content\":\"").flatMap { k =>
      val i = line.indexOf(k)
      if (i < 0) Nil
      else {
        val rest = line.substring(i + k.length)
        val j = rest.indexOf('"')
        if (j < 0) Nil else rest.substring(0, j)
      }
    }.mkString

  def main(args: Array[String]): Unit = {
    val key  = env("DEEPSEEK_API_KEY", "")
    val base = env("DEEPSEEK_API_BASE", "https://api.deepseek.com")
    val model = env("DEEPSEEK_MODEL", "deepseek-chat")
    val question = if (args.nonEmpty) args(0) else "用一句话介绍 Scala 语言"

    if (key.isEmpty) {
      println("没找到 DEEPSEEK_API_KEY，请在环境变量或 .env 里配置")
      return
    }

    val q = question.replace("\\", "\\\\").replace("\"", "\\\"")
    val body = s"""{"model":"$model","stream":true,"messages":[{"role":"user","content":"$q"}]}"""

    println(s"提问: $question\n模型: $model\n--- 回复 ---\n")

    val conn = new URL(base + "/chat/completions").openConnection()
      .asInstanceOf[HttpURLConnection]
    conn.setRequestMethod("POST")
    conn.setRequestProperty("Content-Type", "application/json")
    conn.setRequestProperty("Authorization", "Bearer " + key)
    conn.setChunkedStreamingMode(1024)
    conn.setDoOutput(true)

    val out = new PrintWriter(new OutputStreamWriter(conn.getOutputStream, "UTF-8"))
    out.write(body)
    out.close()

    if (conn.getResponseCode != 200) {
      println("HTTP " + conn.getResponseCode + " " + conn.getResponseMessage)
      return
    }

    val reader = new BufferedReader(new InputStreamReader(conn.getInputStream, "UTF-8"))
    var line: String = null
    while ({ line = reader.readLine(); line != null }) {
      if (line.startsWith("data:")) {
        val data = line.substring(5).trim
        if (data != "[DONE]") print(extractDelta(data))
      }
    }
    println("\n--- 结束 ---")
  }
}
