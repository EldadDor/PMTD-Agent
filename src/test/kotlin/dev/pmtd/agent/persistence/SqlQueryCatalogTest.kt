package dev.pmtd.agent.persistence

import java.net.URLClassLoader
import java.net.URLConnection
import java.nio.file.Files
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.core.io.ByteArrayResource
import org.springframework.core.io.Resource
import org.springframework.core.io.support.PathMatchingResourcePatternResolver

class SqlQueryCatalogTest {
    private fun resource(name: String, xml: String): Resource =
        ByteArrayResource(xml.toByteArray(Charsets.UTF_8), name)

    @Test
    fun `loads CDATA statements and update attributes from multiple resources`() {
        val catalog = SqlQueryCatalog(arrayOf(
            resource("first-queries.xml", """<queries>
                <query id="catalog.find"><![CDATA[SELECT * FROM title WHERE id = :id AND rating < :rating]]></query>
                </queries>"""),
            resource("second-queries.xml", """<queries>
                <query id="catalog.update" update="true"><![CDATA[UPDATE title SET name = :name WHERE id = :id]]></query>
                </queries>"""),
        ))

        assertThat(catalog.getByQueryId("catalog.find").trim())
            .isEqualTo("SELECT * FROM title WHERE id = :id AND rating < :rating")
        assertThat(catalog.isUpdate("catalog.find")).isFalse()
        assertThat(catalog.getByQueryId("catalog.update").trim())
            .isEqualTo("UPDATE title SET name = :name WHERE id = :id")
        assertThat(catalog.isUpdate("catalog.update")).isTrue()
    }

    @Test
    fun `missing query ID fails clearly`() {
        val catalog = SqlQueryCatalog(arrayOf(resource("one-queries.xml", "<queries/>")))
        assertThatThrownBy { catalog.getByQueryId("unknown.query") }
            .hasMessageContaining("unknown.query")
    }

    @Test
    fun `duplicate IDs in separate files are rejected`() {
        val statement = "<queries><query id=\"duplicate\"><![CDATA[SELECT 1]]></query></queries>"
        assertThatThrownBy {
            SqlQueryCatalog(arrayOf(resource("first-queries.xml", statement), resource("second-queries.xml", statement)))
        }.hasMessageContaining("duplicate")
    }

    @Test
    fun `malformed XML is rejected at catalog startup`() {
        assertThatThrownBy { SqlQueryCatalog(arrayOf(resource("broken-queries.xml", "<queries><query>"))) }
            .isInstanceOf(Exception::class.java)
    }

    @Test
    fun `DTD and external entities are rejected`() {
        val xml = """<!DOCTYPE queries [<!ENTITY leak SYSTEM "file:///not-a-real-file">]>
            <queries><query id="test"><![CDATA[SELECT 1]]>&leak;</query></queries>"""
        assertThatThrownBy { SqlQueryCatalog(arrayOf(resource("unsafe-queries.xml", xml))) }
            .isInstanceOf(Exception::class.java)
    }

    @Test
    fun `classpath pattern discovers matching files inside a jar`(@TempDir directory: java.nio.file.Path) {
        val jar = directory.resolve("fixtures.jar")
        JarOutputStream(Files.newOutputStream(jar)).use { out ->
            listOf("queries/", "queries/nested/").forEach { path ->
                out.putNextEntry(JarEntry(path))
                out.closeEntry()
            }
            mapOf(
                "queries/nested/sample-queries.xml" to "<queries><query id=\"jar.query\"><![CDATA[SELECT :value]]></query></queries>",
                "queries/nested/ignored.xml" to "not XML",
            ).forEach { (path, content) ->
                out.putNextEntry(JarEntry(path))
                out.write(content.toByteArray(Charsets.UTF_8))
                out.closeEntry()
            }
        }
        val previousCacheSetting = URLConnection.getDefaultUseCaches("jar")
        URLConnection.setDefaultUseCaches("jar", false)
        try {
            URLClassLoader(arrayOf(jar.toUri().toURL()), null).use { classLoader ->
                val resources = PathMatchingResourcePatternResolver(classLoader)
                    .getResources("classpath*:queries/**/*-queries.xml")
                assertThat(resources).hasSize(1)
                assertThat(SqlQueryCatalog(resources).getByQueryId("jar.query").trim()).isEqualTo("SELECT :value")
            }
        } finally {
            URLConnection.setDefaultUseCaches("jar", previousCacheSetting)
        }
    }
}
