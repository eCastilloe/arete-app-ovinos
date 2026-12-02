package com.arete.app.data.model

import java.time.LocalDate
import java.util.Locale

/*
 * HU-25 · Asistente de parto (RF-06, CU-05). Reglas del formulario que se revisan en el celular.
 * El servidor vuelve a validar todo al guardar (HU-26): ventana del mes (RN-03, OV002), madre (OV006),
 * crías y foto (OV003–OV005).
 */

/** Mismo límite que la API (`PartoCrear`: entre 1 y 5 crías). */
const val MAX_LAMBS = 5

/** CA-N01.3: la foto del parto se comprime a 500 KB o menos antes de guardarla y subirla. */
const val MAX_BIRTH_PHOTO_BYTES = 500 * 1024

enum class ConceptionMethod(val label: String, val code: String) {
    NATURAL("Monta", "MN"), INSEMINATION("Inseminación", "IA"), EMBRYO("Embrión", "TE")
}

/** Los pasos del asistente, en el orden de la historia: madre → fecha/semental → crías → foto → resumen. */
enum class BirthStep(val title: String) {
    MOTHER("Madre"), DATE_AND_SIRE("Fecha y semental"), LAMBS("Crías"), PHOTO("Foto"), SUMMARY("Resumen")
}

data class LambDraft(
    val sex: AnimalSex = AnimalSex.FEMALE,
    val weightKg: String = "",
    val color: String = "",
    val alive: Boolean = true
)

/**
 * Foto ya comprimida y guardada en el celular. El hash y el tamaño los pide la API (FotoCrear).
 * El id se fija al tomarla: un reintento manda la misma foto y el servidor no la duplica.
 */
data class BirthPhoto(val path: String, val sizeBytes: Int, val sha256: String,
                      val id: String = java.util.UUID.randomUUID().toString())

data class BirthForm(
    val motherId: String? = null,
    val motherFolio: String = "",
    val date: String = "",
    val sireId: String? = null,
    val method: ConceptionMethod? = null,
    val lambs: List<LambDraft> = listOf(LambDraft()),
    val photo: BirthPhoto? = null
) {
    val liveLambs get() = lambs.count { it.alive }
}

/** Lo que el asistente necesita del rancho activo: la madre propuesta y los animales para elegir madre y semental. */
data class BirthContext(
    val ranchId: String,
    val ranchName: String,
    val canCapture: Boolean,
    val mother: AnimalRecord,
    val records: List<AnimalRecord>,
    val isDemo: Boolean = false,
    /** HU-25: el guardado todavía es simulado; la pantalla lo avisa. HU-26 lo pone en false. */
    val simulatedSave: Boolean = false
) {
    /** Sementales que se pueden elegir: machos activos y propios del rancho. */
    val sires: List<AnimalRecord> get() = records.filter {
        it.ranchId == ranchId && it.form.sex == AnimalSex.MALE && it.situation == AnimalSituation.ACTIVE &&
            !it.isDeleted && !it.isExternal
    }.sortedBy { it.form.folio }

    fun byId(id: String?): AnimalRecord? = id?.let { wanted -> records.firstOrNull { it.id == wanted } ?: mother.takeIf { it.id == wanted } }

    /** Busca por folio sin importar mayúsculas; solo animales propios del rancho. */
    fun byFolio(folio: String): AnimalRecord? {
        val wanted = folio.trim()
        if (wanted.isEmpty()) return null
        return (records + mother).firstOrNull { it.ranchId == ranchId && !it.isExternal && it.form.folio.equals(wanted, ignoreCase = true) }
    }
}

/**
 * Resultado del guardado. [simulated]: HU-25, nada se envió. [queued]: sin señal, quedó en la
 * cola del celular (CU-05 7a). [photoPending]: el parto ya está en el servidor pero la foto
 * todavía no se sube; se reintenta sola. [lambFolios]: folios que asignó el servidor a las vivas.
 */
data class BirthReceipt(val id: String, val motherFolio: String, val birthType: String,
                        val bornCount: Int, val liveCount: Int, val simulated: Boolean = false,
                        val queued: Boolean = false, val photoPending: Boolean = false,
                        val lambFolios: List<String> = emptyList())

/** Claves de error por campo; las crías usan `lamb-<índice>-<campo>`. */
object BirthField {
    const val MOTHER = "mother"
    const val DATE = "date"
    const val SIRE = "sire"
    const val LAMBS = "lambs"
    const val PHOTO = "photo"
    fun lambWeight(index: Int) = "lamb-$index-weight"
    fun lambColor(index: Int) = "lamb-$index-color"
}

/** Situación con el género del animal: "Muerta" para una hembra, "Muerto" para un macho. */
fun situationLabel(animal: AnimalRecord): String = if (animal.form.sex == AnimalSex.MALE) animal.situation.label else when (animal.situation) {
    AnimalSituation.ACTIVE -> "Activa"
    AnimalSituation.SOLD -> "Vendida"
    AnimalSituation.DEAD -> "Muerta"
    AnimalSituation.CULLED -> "Desecho"
    AnimalSituation.TRANSFERRED -> "Transferida"
}

fun birthTypeLabel(lambs: Int): String = when (lambs) {
    1 -> "Simple"
    2 -> "Gemelar"
    3 -> "Triple"
    4 -> "Cuádruple"
    5 -> "Quíntuple"
    else -> "Sin crías"
}

/** "Guardar parto de 2 crías" (docs/05: botones que dicen lo que hacen). */
fun birthSaveLabel(lambs: Int): String = "Guardar parto de $lambs ${if (lambs == 1) "cría" else "crías"}"

/** CA-06.6: "4 crías vivas — elegibles para arete SINIIGA". */
fun liveLambsSummary(live: Int): String = when (live) {
    0 -> "Ninguna cría nació viva"
    1 -> "1 cría viva — elegible para arete SINIIGA"
    else -> "$live crías vivas — elegibles para arete SINIIGA"
}

fun parseLambWeight(text: String): Double? = text.trim().replace(',', '.').takeIf { it.isNotEmpty() }?.toDoubleOrNull()

fun formatKb(bytes: Int): String = String.format(Locale.forLanguageTag("es-MX"), "%d KB", (bytes + 1023) / 1024)

/** Campos que revisa cada paso; al guardar se revisan todos. */
fun BirthStep.fields(form: BirthForm): Set<String> = when (this) {
    BirthStep.MOTHER -> setOf(BirthField.MOTHER)
    BirthStep.DATE_AND_SIRE -> setOf(BirthField.DATE, BirthField.SIRE)
    BirthStep.LAMBS -> setOf(BirthField.LAMBS) + form.lambs.indices.flatMap { listOf(BirthField.lambWeight(it), BirthField.lambColor(it)) }
    BirthStep.PHOTO -> setOf(BirthField.PHOTO)
    BirthStep.SUMMARY -> emptySet()
}

/** Paso donde vive cada error, para llevar al usuario directo al campo. */
fun stepOf(field: String): BirthStep = when {
    field == BirthField.MOTHER -> BirthStep.MOTHER
    field == BirthField.DATE || field == BirthField.SIRE -> BirthStep.DATE_AND_SIRE
    field == BirthField.PHOTO -> BirthStep.PHOTO
    else -> BirthStep.LAMBS
}

/** Todas las reglas del parto que se pueden revisar sin el servidor (CA-06.3, CA-06.5, RN-02, RN-03). */
fun validateBirth(form: BirthForm, context: BirthContext, today: LocalDate): Map<String, String> = buildMap {
    val mother = context.byId(form.motherId)
    val motherMessage = when {
        mother == null && form.motherFolio.isNotBlank() -> "No encontramos el folio ${form.motherFolio.trim()} en este rancho."
        mother == null -> "Elige la madre del parto."
        mother.form.sex != AnimalSex.FEMALE -> "El ${mother.form.folio} es macho. La madre debe ser una hembra."
        mother.isDeleted || mother.situation != AnimalSituation.ACTIVE ->
            "La ${mother.form.folio} está dada de baja (${situationLabel(mother)}). Solo se registran partos de hembras activas."
        mother.isExternal || mother.ranchId != context.ranchId -> "La madre debe ser una hembra de este rancho."
        else -> null
    }
    motherMessage?.let { put(BirthField.MOTHER, it) }

    val date = parseBirthDate(form.date)
    val motherBirth = mother?.form?.birthDate?.let(::parseBirthDate)
    when {
        date == null -> put(BirthField.DATE, "Escribe la fecha del parto (dd/mm/aaaa).")
        date > today -> put(BirthField.DATE, "La fecha del parto no puede ser futura.")
        // RN-03: solo el mes en curso. El servidor decide con su reloj; aquí se avisa antes de capturar todo.
        date.year != today.year || date.month != today.month ->
            put(BirthField.DATE, "Fuera de la ventana de registro: solicita el alta a la Asociación.")
        motherBirth != null && date <= motherBirth -> put(BirthField.DATE, "La fecha del parto debe ser posterior al nacimiento de la madre.")
    }

    form.sireId?.let { id ->
        if (context.sires.none { it.id == id }) put(BirthField.SIRE, "Elige un semental activo de este rancho o deja \"Sin registrar\".")
    }

    if (form.lambs.size !in 1..MAX_LAMBS) put(BirthField.LAMBS, "Un parto debe tener entre 1 y $MAX_LAMBS crías.")
    form.lambs.forEachIndexed { index, lamb ->
        if (lamb.weightKg.isNotBlank()) {
            val weight = parseLambWeight(lamb.weightKg)
            if (weight == null || weight <= 0 || weight >= 15) put(BirthField.lambWeight(index), "Escribe un peso mayor a 0 y menor a 15 kg.")
        }
        if (lamb.color.trim().length > 40) put(BirthField.lambColor(index), "El color admite hasta 40 caracteres.")
    }

    val photo = form.photo
    when {
        photo == null -> put(BirthField.PHOTO, "Toma la foto de las crías con la madre.")
        photo.sizeBytes > MAX_BIRTH_PHOTO_BYTES -> put(BirthField.PHOTO, "La foto pesa más de 500 KB. Vuelve a tomarla.")
    }
}

/**
 * HU-26: cuerpo de POST /ranchos/{id}/partos (PartoCrear). Es el mismo que va en la cola sin
 * señal (HU-41 usa el mismo esquema). Solo se llama con un formulario ya validado.
 */
fun BirthForm.apiBody(birthId: String, capturedAt: String): com.google.gson.JsonObject {
    val photo = requireNotNull(photo) { "El parto requiere foto" }
    return com.google.gson.JsonObject().apply {
        addProperty("id", birthId)
        addProperty("madre_id", requireNotNull(motherId))
        addProperty("fecha_parto", requireNotNull(parseBirthDate(date)).toString())
        addProperty("semental_id", sireId)
        addProperty("metodo_concepcion", method?.code)
        addProperty("capturado_en", capturedAt)
        add("crias", com.google.gson.JsonArray().apply {
            lambs.forEach { lamb ->
                add(com.google.gson.JsonObject().apply {
                    addProperty("sexo", if (lamb.sex == AnimalSex.FEMALE) "H" else "M")
                    addProperty("nacio_vivo", lamb.alive)
                    addProperty("peso_nacimiento_kg", parseLambWeight(lamb.weightKg))
                    addProperty("color", lamb.color.trim().ifEmpty { null })
                })
            }
        })
        add("fotos", com.google.gson.JsonArray().apply {
            add(com.google.gson.JsonObject().apply {
                addProperty("id", photo.id)
                addProperty("sha256", photo.sha256)
                addProperty("mime", "image/jpeg")
                addProperty("tamano_bytes", photo.sizeBytes)
            })
        })
    }
}
