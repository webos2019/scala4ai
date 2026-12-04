package com.aicscala

import org.apache.pekko.actor.ActorSystem
import org.apache.pekko.http.scaladsl.Http

import scala.io.StdIn
import scala.concurrent.ExecutionContext.Implicits.global

object Main {
  def main(args: Array[String]): Unit = {
    // 命令行参数：Main [端口] [模型] [上游地址] [静态目录]
    Config.setCliArgs(args)
    implicit val system: ActorSystem = ActorSystem("aicscala")
    val api = new Api
    val binding = Http().newServerAt("0.0.0.0", Config.port).bind(api.route)

    println(s"AIC Scala 启动中: http://0.0.0.0:${Config.port}")
    println(s"模型: ${Config.model}  上游: ${Config.apiBase}")
    println(s"静态目录: ${Config.staticDir}")
    println("按回车键停止服务...")

    binding.onComplete { result =>
      result.fold(
        e => println(s"服务绑定失败: ${e.getMessage}"),
        _ => println(s"服务已就绪: http://localhost:${Config.port}")
      )
    }

    StdIn.readLine()
    binding.flatMap(_.unbind()).onComplete { _ =>
      system.terminate()
      println("服务已停止")
    }
  }
}
