package com.aicscala

import org.apache.pekko.actor.ActorSystem
import org.apache.pekko.http.scaladsl.server.Directives._
import org.apache.pekko.http.scaladsl.server.Route
import org.apache.pekko.http.scaladsl.model._
import org.apache.pekko.http.scaladsl.model.headers.RawHeader
import org.apache.pekko.stream.scaladsl.Source
import org.apache.pekko.util.ByteString
import io.circe._
import io.circe.parser._
import io.circe.syntax._

import java.io.File
import scala.util.{Try, Success, Failure}
import scala.concurrent.duration._

class Api(implicit system: ActorSystem) {
  import system.dispatcher
  private val chat = new ChatService
  private val staticDir = new File(Config.staticDir)
  private val indexFile = new File(staticDir, "index.html")

  private def jsonResponse(json: Json): Route =
    complete(HttpResponse(entity = HttpEntity(ContentTypes.`application/json`, json.noSpaces)))

  /** 读 JSON body（手动解析，避免缺 circe unmarshaller） */
  private def withJsonBody(f: Json => Route): Route =
    entity(as[String]) { raw =>
      parse(raw).toOption match {
        case Some(json) => f(json)
        case None => error("请求体不是合法 JSON")
      }
    }

  private def error(msg: String, status: StatusCode = StatusCodes.BadRequest): Route =
    complete(HttpResponse(status = status, entity = HttpEntity(ContentTypes.`application/json`, Json.obj("error" -> Json.fromString(msg)).noSpaces)))

  private def parseBody(body: String): Either[String, Json] =
    parse(body).fold(e => Left(e.message), Right(_))

  val route: Route = {
    concat(
      path("api" / "health") {
        get { jsonResponse(Json.obj("status" -> Json.fromString("ok"), "model" -> Json.fromString(Config.model))) }
      },

      path("api" / "chat") {
        post {
          entity(as[String]) { raw =>
            parseBody(raw) match {
              case Left(err) => error(s"请求解析失败: $err")
              case Right(json) => complete(chat.streamResponse(json, "127.0.0.1"))
            }
          }
        }
      },

      path("api" / "conversations") {
        get {
          parameter("sessionId".as[String]) { sid =>
            jsonResponse(ConversationStore.getOrCreate(sid).dto)
          }
        } ~ post {
          entity(as[String]) { raw =>
            parseBody(raw) match {
              case Left(err) => error(err)
              case Right(json) =>
                val sid = json.hcursor.downField("sessionId").as[String].getOrElse("")
                if (sid.isEmpty) error("sessionId 必填")
                else {
                  val title = json.hcursor.downField("title").as[String].getOrElse("新对话")
                  val (conv, _) = ConversationStore.create(sid, title)
                  jsonResponse(Json.obj(
                    "conversationId" -> Json.fromString(conv.id),
                    "title" -> Json.fromString(conv.title),
                    "threadId" -> Json.fromString(conv.id),
                    "lastActiveAt" -> Json.fromString(conv.lastActiveAt),
                    "hasMessages" -> Json.fromBoolean(false),
                  ))
                }
            }
          }
        }
      },

      path("api" / "conversations" / Segment) { convId =>
        get {
          parameter("sessionId".as[String]) { sid =>
            jsonResponse(ConversationStore.hydration(sid, convId))
          }
        } ~ patch {
          entity(as[String]) { raw =>
            parseBody(raw) match {
              case Left(err) => error(err)
              case Right(json) =>
                val sid = json.hcursor.downField("sessionId").as[String].getOrElse("")
                if (sid.isEmpty) error("sessionId 必填")
                else {
                  json.hcursor.downField("title").as[String].toOption.foreach(t => ConversationStore.rename(sid, convId, t))
                  if (json.hcursor.downField("select").as[Boolean].getOrElse(false)) ConversationStore.select(sid, convId)
                  if (json.hcursor.downField("touch").as[Boolean].getOrElse(false)) ConversationStore.touch(sid, convId)
                  jsonResponse(ConversationStore.getOrCreate(sid).dto)
                }
            }
          }
        } ~ delete {
          parameter("sessionId".as[String]) { sid =>
            ConversationStore.delete(sid, convId)
            jsonResponse(Json.obj(
              "ok" -> Json.fromBoolean(true),
              "selectedConversationId" -> Json.fromString(ConversationStore.getOrCreate(sid).selected),
            ))
          }
        }
      },

      // ═══ 知识库 RAG ═══
      pathPrefix("kb") {
        // 上传文档（文本）
        path("upload") {
          post {
            withJsonBody { body =>
              val sid = body.hcursor.downField("sessionId").as[String].toOption.filter(_.nonEmpty)
              sid match {
                case None => error("sessionId 必填")
                case Some(s) =>
                  val title = body.hcursor.downField("title").as[String].toOption.getOrElse("未命名文档")
                  val text = body.hcursor.downField("text").as[String].toOption.getOrElse("")
                  if (text.trim.isEmpty) error("text 必填")
                  else {
                    val doc = KbStore.upload(s, title, text, "text")
                    jsonResponse(Json.obj(
                      "docId" -> Json.fromString(doc.docId),
                      "title" -> Json.fromString(doc.title),
                      "charCount" -> Json.fromInt(doc.charCount),
                      "chunkCount" -> Json.fromInt(KbStore.documentChunks(s, doc.docId).size),
                    ))
                  }
              }
            }
          }
        } ~
        // 文档列表
        path("documents") {
          get {
            parameter("sessionId".as[String]) { sid =>
              val docs = KbStore.listDocuments(sid)
              jsonResponse(Json.obj(
                "sessionId" -> Json.fromString(sid),
                "documents" -> Json.arr(docs.map(_.toJson): _*),
              ))
            }
          }
        } ~
        // 文档分块 / 删除
        path("documents" / Segment) { docId =>
          get {
            parameter("sessionId".as[String]) { sid =>
              val chunks = KbStore.documentChunks(sid, docId)
              jsonResponse(Json.obj(
                "docId" -> Json.fromString(docId),
                "chunks" -> Json.arr(chunks.map(_.toJson): _*),
              ))
            }
          } ~
          delete {
            parameter("sessionId".as[String]) { sid =>
              val ok = KbStore.deleteDocument(sid, docId)
              if (ok) jsonResponse(Json.obj("ok" -> Json.fromBoolean(true)))
              else error("文档不存在", StatusCodes.NotFound)
            }
          }
        } ~
        // 检索
        path("search") {
          post {
            withJsonBody { body =>
              val sid = body.hcursor.downField("sessionId").as[String].toOption.filter(_.nonEmpty)
              val q = body.hcursor.downField("query").as[String].toOption.getOrElse("")
              (sid, q.trim) match {
                case (None, _) => error("sessionId 必填")
                case (Some(s), "") => error("query 必填")
                case (Some(s), q2) =>
                  val chunks = KbStore.search(s, q2)
                  jsonResponse(Json.obj(
                    "query" -> Json.fromString(q2),
                    "results" -> Json.arr(chunks.map(_.toJson): _*),
                  ))
              }
            }
          }
        } ~
        // 统计
        path("stats") {
          get {
            parameter("sessionId".as[String]) { sid =>
              jsonResponse(KbStore.stats(sid))
            }
          }
        } ~
        // 接地问答
        path("ask") {
          post {
            withJsonBody { body =>
              val sid = body.hcursor.downField("sessionId").as[String].toOption.filter(_.nonEmpty)
              val q = body.hcursor.downField("question").as[String].toOption.getOrElse("")
              sid match {
                case None => error("sessionId 必填")
                case Some(s) if q.trim.isEmpty => error("question 必填")
                case Some(s) =>
                  val kb = new KbService
                  onSuccess(kb.ask(s, q.trim)) { result =>
                    jsonResponse(result)
                  }
              }
            }
          }
        }
      },

      // ═══ Agentic RAG ═══
      pathPrefix("agentic") {
        // 元信息
        path("meta") {
          get {
            jsonResponse(Json.obj(
              "source" -> Json.fromString("agentic"),
              "maxIterations" -> Json.fromInt(3),
              "tools" -> Json.arr(Json.fromString("kb")),
              "flow" -> Json.arr(Seq("planning", "retrieval", "critique", "refine", "generate").map(Json.fromString): _*),
            ))
          }
        } ~
        // 同步问答（完整轨迹）
        path("answer") {
          post {
            withJsonBody { body =>
              val sid = body.hcursor.downField("sessionId").as[String].toOption.filter(_.nonEmpty)
              val q = body.hcursor.downField("question").as[String].toOption.getOrElse("")
              val maxIter = body.hcursor.downField("maxIterations").as[Int].toOption.getOrElse(3)
              (sid, q.trim) match {
                case (None, _) => error("sessionId 必填")
                case (Some(s), "") => error("question 必填")
                case (Some(s), q2) =>
                  val svc = new AgenticService
                  onSuccess(svc.answer(s, q2, maxIter)) { result =>
                    jsonResponse(result)
                  }
              }
            }
          }
        } ~
        // 流式问答（step 行 + final 行）
        path("stream") {
          post {
            withJsonBody { body =>
              val sid = body.hcursor.downField("sessionId").as[String].toOption.filter(_.nonEmpty)
              val q = body.hcursor.downField("question").as[String].toOption.getOrElse("")
              val maxIter = body.hcursor.downField("maxIterations").as[Int].toOption.getOrElse(3)
              (sid, q.trim) match {
                case (None, _) => error("sessionId 必填")
                case (Some(s), "") => error("question 必填")
                case (Some(s), q2) =>
                  val svc = new AgenticService
                  val lines: Source[String, _] = svc.stream(s, q2, maxIter)
                  complete(HttpResponse(
                    status = StatusCodes.OK,
                    entity = HttpEntity(ContentType(MediaType.customBinary("application", "x-ndjson", MediaType.Compressible, Nil, Map.empty, false)),
                      lines.map(ByteString(_))),
                  ))
              }
            }
          }
        }
      },

      // Hello Scala 示例页：交互式 —— ?n=25 由 Scala 现场算 fib(n)，每次请求结果都不同
      path("hello") {
        get {
          extractRequest { req =>
          // ── 以下是每次请求都会真实执行的 Scala 代码 ──

          def fib(n: Int): Int = n match {
            case 0 | 1 => 1
            case _    => fib(n - 1) + fib(n - 2)
          }
          // 读取用户传入的 n（这是页面动态的关键：输入不同，结果不同）
          val nRaw = req.uri.query().get("n").getOrElse("20")
          val n = try scala.math.min(math.max(nRaw.trim.toInt, 0), 30) catch { case _: Throwable => 20 }
          val fibResult = fib(n)
          val tookMs = {
            val t0 = System.nanoTime()
            fib(n)
            (System.nanoTime() - t0) / 1000000
          }
          val squares = (1 to 10).map(x => x * x).sum
          val words = scala.collection.immutable.List("scala", "is", "fun", "hello")
          val filtered = words.filter(_.length > 4).mkString(", ")
          val safeDiv = Try(100 / 0) match {
            case Success(v) => v.toString
            case Failure(e) => s"捕获异常: ${e.getClass.getSimpleName}: ${e.getMessage}"
          }
          val (even, odd) = (1 to 10).partition(_ % 2 == 0)
          val codeLines = scala.collection.immutable.List(
            (s"fib($n)   (用户传入的参数，Scala 现场递归求值)", fibResult.toString),
            ("words.filter(_.length > 4).mkString(\", \")", filtered),
            ("Try(100 / 0) match { case Failure(e) => ... }", safeDiv),
            ("(1 to 10).partition(_ % 2 == 0)", s"even=${even.mkString("[", ", ", "]")}, odd=${odd.mkString("[", ", ", "]")}"),
          )
          val scalaVer = scala.util.Properties.versionString
          val jvm = System.getProperty("java.version")
          val now = java.time.LocalDateTime.now(java.time.ZoneId.of("Asia/Shanghai"))
            .format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
          val rows = codeLines.map { case (c, r) => s"""<tr><td class="code">$c</td><td class="res">$r</td></tr>""" }.mkString("\n")
          val html =
            s"""<!doctype html><html lang="zh"><head><meta charset="utf-8"><title>Hello Scala</title>
               |<style>body{font-family:system-ui;background:#0f1218;color:#e2e8f0;margin:0;padding:2.5rem 3rem}
               |h1{font-size:1.9rem;margin:0 0 .25rem}p{color:#94a3b8}
               |.tag{display:inline-block;background:#6acc9f22;color:#6acc9f;border:1px solid #6acc9f55;
               |border-radius:999px;padding:.15rem .7rem;font-size:.8rem;margin-right:.5rem}
               |table{width:100%;border-collapse:collapse;margin-top:1.25rem;max-width:44rem}
               |td{padding:.45rem .7rem;border-bottom:1px solid #1e2530;vertical-align:top;font-size:.85rem}
               |.code{color:#7dd3fc;font-family:monospace;white-space:pre}
               |.res{color:#6acc9f;font-family:monospace;white-space:pre-wrap}
               |.meta{color:#64748b;font-size:.8rem;margin-top:1.25rem}
               |.form{margin-top:1.5rem;display:flex;gap:.5rem;align-items:center}
               |.form input{background:#0f1218;color:#e2e8f0;border:1px solid #334155;border-radius:.5rem;
               |padding:.5rem .75rem;font-size:.9rem;width:7rem}
               |.form button{background:#6acc9f;color:#0f1218;border:none;border-radius:.5rem;
               |padding:.5rem 1rem;font-size:.9rem;font-weight:600;cursor:pointer}
               |</style></head><body>
               |<h1>Hello, Scala!</h1>
               |<p>这不是静态页面 —— 页面内容由 Scala 服务端<b>现场执行</b>生成。试试下面这个交互：换一个 n，fib 的结果立刻由服务端重新算给你。</p>
               |<div style="margin-top:1rem">
               |  <span class="tag">Scala $scalaVer</span><span class="tag">JVM $jvm</span>
               |  <span class="tag">Apache Pekko HTTP</span><span class="tag">端口 ${Config.port}</span>
               |</div>
               |<table>
               |$rows
               |</table>
               |<form class="form" method="get" action="/hello">
               |  <input type="number" name="n" value="$n" min="0" max="30" />
               |  <button type="submit">让 Scala 现场算 fib(n)</button>
               |</form>
               |<p class="meta">同一 URL，每次刷新/提交结果都不同 —— 这是服务端 Scala 实时渲染的证据，不是静态文件。
               |服务端时间: $now (Asia/Shanghai) · 运行进程: java.exe (com.aicscala.Main, Scala 编译产物 .class)
               |· <a style="color:#6acc9f" href="/api/health">/api/health</a> 也是这个 Scala 服务返回的。</p>
               |</body></html>""".stripMargin
          complete(HttpResponse(entity = HttpEntity(ContentTypes.`text/html(UTF-8)`, html)))
          }
        }
      },

      // 静态资源：React 构建产物
      path("assets" / Remaining) { file =>
        val f = new File(new File(staticDir, "assets"), file)
        if (f.isFile) getFromFile(f) else complete(StatusCodes.NotFound)
      },
      pathSingleSlash {
        get {
          if (indexFile.isFile) {
            respondWithHeaders(RawHeader("Cache-Control", "no-cache, no-store, must-revalidate")) {
              getFromFile(indexFile)
            }
          } else complete(HttpEntity(ContentTypes.`text/html(UTF-8)`, fallbackHtml))
        }
      },
      getFromResourceDirectory("web")
    )
  }

  /** 没有构建产物时的最小验证页 */
  private val fallbackHtml =
    """<!doctype html><html lang="zh"><head><meta charset="utf-8"><title>AIC Scala</title>
      |<style>body{font-family:system-ui;background:#0f1218;color:#e2e8f0;margin:0;padding:2rem}
      |textarea{width:100%;height:5rem;background:#1b2029;color:#fff;border:1px solid #334155;border-radius:.5rem;padding:.75rem}
      |button{margin-top:.5rem;padding:.5rem 1rem}pre{white-space:pre-wrap;background:#1b2029;padding:1rem;border-radius:.5rem}</style></head>
      |<body><h2>Scala / Pekko 聊天服务已启动</h2><textarea id="q" placeholder="输入问题"></textarea><br>
      |<button onclick="send()">发送</button><pre id="out"></pre>
      |<script>async function send(){const q=document.getElementById('q').value;const r=await fetch('/api/chat',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({messages:[{role:'user',content:q}]})});const reader=r.body.getReader(),dec=new TextDecoder();let buf='';while(true){const{done,value}=await reader.read();if(done)break;buf+=dec.decode(value,{stream:true});const lines=buf.split('\n');buf=lines.pop();for(const l of lines){if(!l.trim())continue;try{const c=JSON.parse(l);if(c.type==='text')document.getElementById('out').textContent+=c.content;if(c.type==='done')break}catch(e){}}}}</script></body></html>""".stripMargin
}
