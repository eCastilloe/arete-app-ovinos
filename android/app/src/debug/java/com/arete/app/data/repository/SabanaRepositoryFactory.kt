package com.arete.app.data.repository

import com.arete.app.data.local.TokenStorage
import com.arete.app.data.model.*
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

// Este archivo completo queda fuera de release. El ejemplo no usa datos de ningún rancho real.
object SabanaRepositoryFactory {
    fun create(tokens: TokenStorage, pending: SabanaRepository): SabanaRepository = object : SabanaRepository {
        override suspend fun getContext(): SabanaContext {
            val session = tokens.getSession()
            return if (session?.isDemo == true) requireNotNull(sabanaContext(session, allowDemo = true)) else pending.getContext()
        }
        override suspend fun generate(request: SabanaRequest): SabanaReady {
            if (tokens.getSession()?.isDemo != true) return pending.generate(request)
            require(request.validate() == null)
            val context = getContext()
            val document = SabanaDocument("Sabana_DE_PRUEBA.xlsx", DemoSabanaFile.create(request), isDemo = true)
            if (tokens.getSession()?.isDemo != true) throw SabanaAccessException()
            return SabanaReady(context, document)
        }
    }
}

object DemoSabanaFile {
    fun create(request: SabanaRequest): ByteArray {
        // Libro mínimo para probar entrega del archivo. No es el generador de 24 columnas de HU-47.
        val text = "ARCHIVO DE PRUEBA - SIN ANIMALES REALES. Nacimiento: ${request.from ?: "sin filtro"} a ${request.to ?: "sin filtro"}. Incluir bajas: ${request.includeInactive}."
        val entries = linkedMapOf(
            "[Content_Types].xml" to """<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/><Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/></Types>""",
            "_rels/.rels" to """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/></Relationships>""",
            "xl/workbook.xml" to """<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="PRUEBA" sheetId="1" r:id="rId1"/></sheets></workbook>""",
            "xl/_rels/workbook.xml.rels" to """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/></Relationships>""",
            "xl/worksheets/sheet1.xml" to """<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData><row r="1"><c r="A1" t="inlineStr"><is><t>$text</t></is></c></row></sheetData></worksheet>"""
        )
        return ByteArrayOutputStream().use { output ->
            ZipOutputStream(output).use { zip -> entries.forEach { (name, value) ->
                zip.putNextEntry(ZipEntry(name)); zip.write(value.toByteArray(Charsets.UTF_8)); zip.closeEntry()
            } }
            output.toByteArray()
        }
    }
}
