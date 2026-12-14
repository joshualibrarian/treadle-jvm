import dev.everydaythings.treadle.LoadOptions
import dev.everydaythings.treadle.load
import dev.everydaythings.treadle.readBundle
import java.nio.file.Path

fun main() {
    val cluster = mapOf("host" to "example.org", "port" to 443, "token" to System.getenv("CLUSTER_TOKEN"))
    val evaluation = load(readBundle(Path.of("service")), LoadOptions(constants = mapOf("cluster" to cluster)))
    evaluation.verify().forEach { System.err.println(it.format()) }
    val web = evaluation.toHost()?.get("web") as Map<*, *>?
    println(web?.filterKeys { it == "replicas" || it == "url" })
}
