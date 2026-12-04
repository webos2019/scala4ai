ThisBuild / scalaVersion := "2.12.18"
ThisBuild / version := "0.1.0"
ThisBuild / organization := "com.aicscala"

lazy val root = (project in file("."))
  .settings(
    name := "aicscala",
    libraryDependencies ++= Seq(
      "org.apache.pekko" %% "pekko-http" % "1.1.2",
      "org.apache.pekko" %% "pekko-actor-typed" % "1.1.2",
      "org.apache.pekko" %% "pekko-stream" % "1.1.2",
      "io.circe" %% "circe-core" % "0.14.10",
      "io.circe" %% "circe-parser" % "0.14.10",
      "org.slf4j" % "slf4j-simple" % "1.7.36",
      "org.scalatest" %% "scalatest" % "3.2.18" % Test
    ),
    scalacOptions ++= Seq("-deprecation", "-feature", "-unchecked"),
    Compile / run / fork := true,
    Compile / run / javaOptions ++= Seq("-Xms128m", "-Xmx768m", "-Dfile.encoding=UTF-8")
  )
