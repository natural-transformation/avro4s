// Note: settings common to all subprojects are defined in project/GlobalPlugin.scala

// The root project is implicit, so we don't have to define it.
// We do need to prevent publishing for it, though:
import sbt._

lazy val root = Project("avro4s", file("."))
  .settings(
    publish := {},
    publishArtifact := false,
    name := "avro4s"
  )
  .aggregate(
    `avro4s-core`,
    `avro4s-cats`,
    `avro4s-kafka`
  )

val `avro4s-core` = project.in(file("avro4s-core"))
  .settings(
    scalacOptions += "-Yretain-trees",
    publishArtifact := true,
    libraryDependencies ++= Seq(
      "com.softwaremill.magnolia1_3" %% "magnolia"      % MagnoliaVersion,
      "org.json4s"                   %% "json4s-native" % Json4sVersion
    )
  )

val `avro4s-cats` = project.in(file("avro4s-cats"))
  .dependsOn(`avro4s-core`)
  .settings(
    publishArtifact := true,
    libraryDependencies ++= Seq(
      "org.typelevel" %% "cats-core" % CatsVersion
    )
  )

val `avro4s-kafka` = project.in(file("avro4s-kafka"))
  .dependsOn(`avro4s-core`)
  .settings(
    libraryDependencies ++= Seq(
      "org.apache.kafka" % "kafka-clients" % KafkaVersion
    )
  )

val benchmarks = project
  .in(file("benchmarks"))
  // The Kafka module is measured through its serde, one message per call.
  .dependsOn(`avro4s-core`, `avro4s-kafka`)
  .enablePlugins(JmhPlugin)
  .settings(
    Test / fork := true,
    // The schema benchmark derives a six-level graph at each invocation.
    Compile / scalacOptions += "-Xmax-inlines:256",
    // sbt-jmh supplies a consistent set of JMH runtime/generator dependencies.
    publishArtifact := false
  )
