package com.aicscala

import java.io.File
import scala.io.Source
import scala.collection.immutable.Map

/** 配置：命令行参数 > 本目录 .env > 原 Python 项目的 .env > 系统环境变量 > 默认值 */
object Config {
  /** 命令行覆盖表：Main 启动时解析后写入，优先级最高 */
  private var cli: Map[String, String] = Map.empty

  /** 命令行参数解析：`Main [端口] [模型] [上游地址] [静态目录]` */
  def setCliArgs(args: Array[String]): Unit = {
    val keys = List("AICSCALA_PORT", "DEEPSEEK_MODEL", "DEEPSEEK_API_BASE", "AICSCALA_STATIC_DIR")
    args.zipWithIndex.foreach { case (a, i) => if (i < keys.length) cli = cli + (keys(i) -> a) }
  }

  private def readEnv(path: String): Map[String, String] = {
    val f = new File(path)
    if (!f.isFile) Map.empty[String, String]
    else {
      try {
        Source.fromFile(f, "UTF-8").getLines()
          .filter(l => l.trim.nonEmpty && !l.trim.startsWith("#") && l.contains("="))
          .map { l =>
            val i = l.indexOf('=')
            val k = l.substring(0, i).trim
            val v = l.substring(i + 1).trim.stripPrefix("\"").stripSuffix("\"")
            k -> v
          }
          .toMap
      } catch { case _: Throwable => Map.empty[String, String] }
    }
  }

  private val fileEnv = readEnv("D:/aicscala/.env") ++ readEnv("D:/aiagten/new-agten/.env")
  private def get(key: String, default: String): String =
    cli.getOrElse(key, fileEnv.getOrElse(key, sys.env.getOrElse(key, default)))

  // 用 def 而非 val：保证命令行参数（启动时设置）优先生效
  def apiKey: String = get("DEEPSEEK_API_KEY", "")
  def apiBase: String = get("DEEPSEEK_API_BASE", "https://api.deepseek.com").stripSuffix("/")
  def model: String = get("DEEPSEEK_MODEL", "deepseek-chat")
  def contextWindow: Int = try get("DEEPSEEK_CONTEXT_WINDOW", "65536").toInt catch { case _: Throwable => 65536 }
  def port: Int = try get("AICSCALA_PORT", "8003").toInt catch { case _: Throwable => 8003 }
  def staticDir: String = get("AICSCALA_STATIC_DIR", "D:/aiagten/new-agten/static/dist")
}
