package dev.pmtd.agent.persistence

import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.io.Resource
import org.springframework.core.io.support.ResourcePatternResolver
import org.w3c.dom.Element

/** Immutable startup snapshot of the application's SQL statements. */
class SqlQueryCatalog(resources: Array<Resource>) {
    private data class Query(val sql: String, val update: Boolean)

    private val queries: Map<String, Query> = buildMap {
        for (resource in resources.sortedBy { it.description }) {
            val document = try {
                val factory = DocumentBuilderFactory.newInstance().apply {
                    setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
                    setFeature("http://xml.org/sax/features/external-general-entities", false)
                    setFeature("http://xml.org/sax/features/external-parameter-entities", false)
                    setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "")
                    setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "")
                    isXIncludeAware = false
                    isExpandEntityReferences = false
                }
                resource.inputStream.use { factory.newDocumentBuilder().parse(it) }
            } catch (error: Exception) {
                throw IllegalStateException("Unable to parse SQL queries from ${resource.description}", error)
            }
            val elements = document.documentElement.getElementsByTagName("query")
            for (index in 0 until elements.length) {
                val element = elements.item(index) as Element
                val id = element.getAttribute("id")
                check(id !in this) { "Duplicate SQL query ID '$id' in ${resource.description}" }
                put(id, Query(element.textContent.trim(), element.getAttribute("update") == "true"))
            }
        }
    }

    fun getByQueryId(id: String): String = query(id).sql

    fun isUpdate(id: String): Boolean = query(id).update

    private fun query(id: String): Query = queries[id] ?: error("SQL query ID '$id' was not found")
}

@Configuration
class SqlQueryConfiguration {
    @Bean
    fun sqlQueryCatalog(resolver: ResourcePatternResolver): SqlQueryCatalog =
        SqlQueryCatalog(resolver.getResources("classpath*:queries/**/*-queries.xml"))
}
