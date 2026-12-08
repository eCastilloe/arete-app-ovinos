@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.arete.app.di

import android.content.Context
import com.arete.app.BuildConfig
import com.arete.app.data.local.TokenStorage
import com.arete.app.data.remote.AnimalApiService
import com.arete.app.data.repository.RemoteAnimalEditorRepository
import com.arete.app.data.remote.ApiService
import com.arete.app.data.remote.AuthInterceptor
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.util.concurrent.TimeUnit
import androidx.room.Room
import com.arete.app.data.local.AppDatabase
import com.arete.app.data.repository.TeamRepositoryFactory
import com.arete.app.data.repository.RemoteTeamRepository
import com.arete.app.data.remote.TeamApiService
import com.arete.app.data.remote.IndicatorsApiService
import com.arete.app.data.repository.IndicatorsRepository
import com.arete.app.data.repository.RemoteIndicatorsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import com.arete.app.data.repository.PermissionInventoryRepository
import com.arete.app.data.repository.PermissionAnimalEditorRepository
import com.arete.app.data.repository.AuthRepository
import com.arete.app.data.repository.SyncRepository
import com.arete.app.data.repository.InventoryRepositoryFactory
import com.arete.app.data.repository.AnimalEditorRepositoryFactory
import com.arete.app.data.repository.AnimalDetailRepositoryFactory
import com.arete.app.data.repository.RemoteAnimalDetailRepository
import com.arete.app.data.repository.AnimalDischargeRepositoryFactory
import com.arete.app.data.repository.RemoteAnimalDischargeRepository
import com.arete.app.data.repository.AnimalDischargeRepository
import com.arete.app.data.remote.DischargeApiService
import com.arete.app.data.local.AnimalPhotoStore
import com.arete.app.alerts.AlertDataSourceFactory
import com.arete.app.alerts.AlertRunner
import com.arete.app.alerts.NotificationAlertPresenter
import com.arete.app.alerts.PreferencesShownAlertStore
import com.arete.app.reader.LectorArete
import com.arete.app.reader.SimulatedLectorArete
import com.arete.app.reader.ForegroundActivity
import com.arete.app.reader.NfcLectorArete
import com.arete.app.reader.QrLectorArete
import com.arete.app.reader.SessionLectorArete
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import com.arete.app.data.repository.ActiveRanchRepository
import com.arete.app.data.repository.scopedInventory
import com.arete.app.data.repository.scopedEditor
import com.arete.app.data.repository.scopedDetail
import com.arete.app.data.repository.AnimalEditorRepository
import com.arete.app.data.repository.AnimalDetailRepository
import com.arete.app.data.repository.AnimalWeightsRepository
import com.arete.app.data.repository.RemoteAnimalWeightsRepository
import com.arete.app.data.repository.scopedWeights
import com.arete.app.alerts.ScopedAlertDataSource
import com.arete.app.data.local.DeviceIdStore
import com.arete.app.data.remote.SyncApiService
import com.arete.app.data.repository.OfflineAnimalEditorRepository
import com.arete.app.data.repository.OfflineAnimalDetailRepository
import com.arete.app.data.repository.OfflineInventoryRepository
import com.arete.app.data.repository.LocalChangesDetailRepository
import com.arete.app.data.repository.LocalChangesInventoryRepository
import com.arete.app.data.model.SyncBadge
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import com.arete.app.data.repository.OfflineRanchSource
import com.arete.app.data.repository.RanchScope
import com.arete.app.data.repository.RemoteWeighingRepository
import com.arete.app.data.repository.WeighingRepository
import com.arete.app.data.repository.RemoteWeaningRepository
import com.arete.app.data.repository.WeaningRepository
import com.arete.app.data.remote.WeaningApiService
import com.arete.app.data.remote.WeighingApiService
import com.arete.app.data.repository.RanchSnapshotRepository
import com.arete.app.data.repository.editorContext
import com.arete.app.data.remote.SnapshotApiService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.arete.app.data.repository.OfflineQueue
import com.arete.app.data.repository.BirthRepository
import com.arete.app.data.remote.BreedingApiService
import com.arete.app.data.repository.BreedingRepository
import com.arete.app.data.repository.RemoteBreedingRepository
import com.arete.app.data.repository.readRanchRecords
import com.arete.app.data.repository.BirthRepositoryFactory
import com.arete.app.data.repository.BirthPhotoUploader
import com.arete.app.data.repository.PreferencesPendingBirthPhotoStore
import com.arete.app.data.repository.RemoteBirthRepository
import com.arete.app.data.repository.SimulatedBirthRepository
import com.arete.app.data.remote.BirthApiService
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import com.arete.app.data.repository.RemoteBirthSource
import com.arete.app.data.repository.BirthDetailRepository
import com.arete.app.data.repository.RemoteBirthDetailRepository
import com.arete.app.data.repository.toBirthContext
import com.arete.app.data.model.RanchAction
import com.arete.app.data.repository.SyncProcessor
import com.arete.app.data.sync.SyncScheduler
import android.os.Build
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import com.arete.app.data.remote.GenealogyApiService
import com.arete.app.data.repository.GenealogyRepository
import com.arete.app.data.repository.GenealogyRepositoryFactory
import com.arete.app.data.repository.RemoteGenealogyRepository
import com.arete.app.alerts.AlertApiService
import com.arete.app.alerts.AlertScope
import com.arete.app.alerts.PreferencesAlertInputCache
import com.arete.app.alerts.RemoteAlertDataSource
import com.arete.app.data.local.SabanaFileStore
import com.arete.app.data.remote.ConnectivityMonitor
import com.arete.app.data.remote.SabanaApiService
import com.arete.app.data.repository.RemoteSabanaRepository
import com.arete.app.data.repository.SabanaRepositoryFactory
import com.arete.app.data.repository.sabanaContext

class AppContainer(private val context: Context) {

    val tokenStorage = TokenStorage(context)

    val database: AppDatabase = Room.databaseBuilder(
        context.applicationContext,
        AppDatabase::class.java,
        "arete.db"
    )
        .addMigrations(AppDatabase.MIGRATION_2_3, AppDatabase.MIGRATION_3_4)
        // Solo la versión 1 (antes de la cola offline) se puede borrar: no tenía capturas.
        // De la 2 en adelante cada cambio necesita su Migration; si falta, la app falla
        // al abrir en lugar de borrar en silencio lo que el usuario no ha subido.
        .fallbackToDestructiveMigrationFrom(dropAllTables = true, 1)
        .build()

    private val loggingInterceptor = HttpLoggingInterceptor().apply {
        level = if (BuildConfig.DEBUG) {
            HttpLoggingInterceptor.Level.BASIC
        } else {
            HttpLoggingInterceptor.Level.NONE
        }
    }

    private val publicClient = OkHttpClient.Builder()
        .addInterceptor(loggingInterceptor)
        .connectTimeout(60, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    private fun <T> createService(client: OkHttpClient, type: Class<T>,
        converter: retrofit2.Converter.Factory = GsonConverterFactory.create()): T = Retrofit.Builder()
        .baseUrl(BuildConfig.API_BASE_URL)
        .client(client)
        .addConverterFactory(converter)
        .build()
        .create(type)

    private val authApi = createService(publicClient, ApiService::class.java)
    private val authenticatedClient = publicClient.newBuilder()
        .addInterceptor(AuthInterceptor(tokenStorage, authApi))
        .build()
    val apiService = createService(authenticatedClient, ApiService::class.java)
    val authRepository = AuthRepository(authApi, tokenStorage, authenticatedApi = apiService)
    val activeRanch = ActiveRanchRepository(tokenStorage, { authRepository.validateSession().getOrThrow() })
    val syncRepository = SyncRepository(database.pendingOperationDao(), tokenStorage)
    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val remoteTeamRepository = RemoteTeamRepository(
        createService(authenticatedClient, TeamApiService::class.java), tokenStorage,
        { authRepository.validateSession().getOrThrow() }, applicationScope)
    val teamRepository = TeamRepositoryFactory.create(context, tokenStorage, remoteTeamRepository, applicationScope)
    // HU-42: copia del rancho activo para consultar y capturar sin señal.
    val ranchSnapshots = RanchSnapshotRepository(database.ranchSnapshotDao(), database.pendingOperationDao(),
        createService(authenticatedClient, SnapshotApiService::class.java))
    private val snapshotDownload = Mutex()
    private fun offlineSource(scope: RanchScope) = OfflineRanchSource({ scope.check().ranch },
        { tokenStorage.getSession()?.takeUnless { it.isDemo }?.userId }, ranchSnapshots)
    // HU-14 limita la consulta al rancho activo; HU-12 aplica los permisos de ese mismo rancho.
    val inventoryRepository = PermissionInventoryRepository(scopedInventory(activeRanch) { scope ->
        // HU-43: con o sin señal, el inventario muestra el estado de lo capturado en este celular.
        LocalChangesInventoryRepository(
            OfflineInventoryRepository(InventoryRepositoryFactory.create(context, tokenStorage, apiService, scope::ranches),
                offlineSource(scope)),
            ranchSnapshots, ::currentUserId)
    }, teamRepository)

    private suspend fun currentUserId() = tokenStorage.getSession()?.takeUnless { it.isDemo }?.userId

    /** HU-43: estado de lo capturado en el rancho; cambia solo al encolar, sincronizar o rechazarse. */
    fun observeSyncBadges(ranchId: String): Flow<Map<String, SyncBadge>> =
        tokenStorage.sessionFlow.map { it?.takeUnless { session -> session.isDemo }?.userId }.distinctUntilChanged()
            .flatMapLatest { user -> user?.let { ranchSnapshots.observeBadges(it, ranchId) } ?: flowOf(emptyMap()) }
    val animalPhotoStore = AnimalPhotoStore(context.applicationContext)
    val animalApiService = createService(authenticatedClient, AnimalApiService::class.java, AnimalApiService.converterFactory())
    // HU-42: buzón de salida y su envío a POST /sync/push.
    private val deviceIdStore = DeviceIdStore(context)
    val offlineQueue = OfflineQueue(database.pendingOperationDao(), tokenStorage, { SyncScheduler.request(context) })
    val syncProcessor = SyncProcessor(database.pendingOperationDao(),
        createService(authenticatedClient, SyncApiService::class.java, SyncApiService.converterFactory()),
        tokenStorage, deviceIdStore::get, Build.MODEL.take(80), BuildConfig.VERSION_NAME.take(20))  // límites de HU-41
    // Cada ViewModel recibe su propio contexto; un formulario anterior no cambia de destino.
    val animalEditorRepository get(): AnimalEditorRepository {
        val scope = activeRanch.scope()
        val online = RemoteAnimalEditorRepository(animalApiService, scope::ranches,
            animalPhotoStore::find, animalPhotoStore::associate, beforeWrite = { scope.check() })
        // Sin señal, el editor abre con la copia del rancho y el alta o la edición queda en la cola (HU-42).
        val source = offlineSource(scope)
        val remote = OfflineAnimalEditorRepository(online, offlineQueue, animalPhotoStore::associate,
            savedContext = { id -> source.load()?.let { (ranch, snapshot) -> snapshot.editorContext(id, ranch, animalPhotoStore::find) } })
        return PermissionAnimalEditorRepository(
            scopedEditor(scope, AnimalEditorRepositoryFactory.create(context, tokenStorage, remote)), teamRepository)
    }
    // La ficha también queda ligada a la visita: con otro rancho activo, su respuesta se descarta.
    val animalDetailRepository get(): AnimalDetailRepository = detailRepository(activeRanch.scope())
    // HU-43: la ficha encima los cambios locales; HU-34 reutiliza esta misma ficha para el pesaje.
    private fun detailRepository(scope: RanchScope): AnimalDetailRepository =
        scopedDetail(scope, AnimalDetailRepositoryFactory.create(context, tokenStorage,
            LocalChangesDetailRepository(
                OfflineAnimalDetailRepository(RemoteAnimalDetailRepository(animalApiService, scope::ranches, animalPhotoStore::find),
                    offlineSource(scope), animalPhotoStore::find),
                { scope.check().ranch }, ranchSnapshots, ::currentUserId, animalPhotoStore::find)))
    // HU-23: genealogía de solo lectura, ligada al rancho activo de la visita (HU-14).
    // La autorización sigue en el servidor; no requiere permiso de edición.
    private val genealogyApi = createService(authenticatedClient, GenealogyApiService::class.java)
    val genealogyRepository get(): GenealogyRepository {
        val scope = activeRanch.scope()
        return GenealogyRepositoryFactory.create(tokenStorage,
            RemoteGenealogyRepository(animalApiService, genealogyApi, scope::ranches))
    }
    // HU-36: pesos y GDP de la ficha, con la misma regla de rancho activo que la ficha.
    val animalWeightsRepository get(): AnimalWeightsRepository = scopedWeights(activeRanch.scope(),
        { tokenStorage.getSession()?.isDemo == true }, RemoteAnimalWeightsRepository(animalApiService))
    // HU-34: pesaje desde la ficha; en línea primero y, sin señal, en la cola (HU-42).
    private val weighingApiService = createService(authenticatedClient, WeighingApiService::class.java)
    val weighingRepository get(): WeighingRepository {
        val scope = activeRanch.scope()
        return RemoteWeighingRepository(detailRepository(scope),
            scopedWeights(scope, { tokenStorage.getSession()?.isDemo == true }, RemoteAnimalWeightsRepository(animalApiService)),
            weighingApiService, offlineQueue, tokenStorage::getSession, beforeWrite = { scope.check() })
    }
    // HU-35: confirmar destete desde la ficha de la cría; mismas reglas de rancho activo y cola que el pesaje.
    private val weaningApiService = createService(authenticatedClient, WeaningApiService::class.java)
    val weaningRepository get(): WeaningRepository {
        val scope = activeRanch.scope()
        return RemoteWeaningRepository(detailRepository(scope), weaningApiService, offlineQueue,
            tokenStorage::getSession, beforeWrite = { scope.check() },
            hasPending = { ranchId, animalId ->
                val userId = tokenStorage.getSession()?.userId
                userId != null && animalId in pendingWeaningLambs(userId, ranchId)
            }, onSaved = { animalId ->
                // El destete ya está confirmado o encolado: quitar el aviso no debe dejar la pantalla
                // en "Guardando…" mientras un recorrido de avisos (con llamadas de red) tiene el candado.
                applicationScope.launch {
                    try {
                        alertRunner.cancelForWeaning(animalId) {
                            val ranch = scope.check()
                            val session = requireNotNull(tokenStorage.getSession())
                            check(session.sessionId == ranch.sessionId)
                            alertInputCache.removeWeaning(requireNotNull(session.userId), ranch.ranch.ranchId, animalId)
                        }
                    } catch (e: CancellationException) { throw e
                    } catch (_: Exception) {
                        // El siguiente recorrido de HU-39 vuelve a validar la cría.
                    }
                }
            })
    }

    /** HU-35: crías con un destete en la cola del usuario para ese rancho (aún sin enviar). */
    private suspend fun pendingWeaningLambs(userId: String, ranchId: String): Set<String> =
        database.pendingOperationDao().pendingFor(userId, ranchId, RemoteWeaningRepository.ENTITY)
            .mapNotNull { operation -> runCatching {
                com.google.gson.JsonParser.parseString(operation.payload).asJsonObject.get("cria_id")?.asString
            }.getOrNull() }
            .toSet()
    private val dischargeApiService = createService(authenticatedClient, DischargeApiService::class.java)
    // La baja (HU-22) usa el rancho activo de su pantalla y lo revisa justo antes de enviarla.
    val animalDischargeRepository get(): AnimalDischargeRepository {
        val scope = activeRanch.scope()
        return AnimalDischargeRepositoryFactory.create(context, tokenStorage,
            RemoteAnimalDischargeRepository({ animalApiService.animal(it).toRecord() }, dischargeApiService,
                scope::ranches, tokenStorage::getSession, beforeWrite = { scope.check() }))
    }
    // HU-25/HU-26: asistente de parto. Lee la madre y el rancho activo con permiso de lectura y decide la
    // captura con puede_capturar (HU-12); guarda en la API y, sin señal, el parto va a la cola (HU-42).
    private val birthApiService = createService(authenticatedClient, BirthApiService::class.java)
    // La URL firmada ya autoriza la subida y la lectura en el bucket (HU-05): esas peticiones van sin la
    // sesión de la API y sin log, para que el token temporal de la URL no quede en logcat.
    private val storageClient = OkHttpClient.Builder()
        .connectTimeout(60, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).writeTimeout(60, TimeUnit.SECONDS).build()
    private val pendingBirthPhotos = PreferencesPendingBirthPhotoStore(context)
    val birthPhotoUploader = BirthPhotoUploader(birthApiService, pendingBirthPhotos,
        put = { url, headers, bytes ->
            withContext(Dispatchers.IO) {
                val type = (headers.entries.firstOrNull { it.key.equals("content-type", true) }?.value ?: BirthPhotoUploader.MIME).toMediaType()
                val request = Request.Builder().url(url).put(bytes.toRequestBody(type))
                    .apply { headers.forEach { (name, value) -> header(name, value) } }.build()
                storageClient.newCall(request).execute().use { it.code }
            }
        })
    val birthRepository: BirthRepository get() {
        val scope = activeRanch.scope()
        // Lectura, no edición: quien solo tiene permiso de captura también registra partos (HU-12).
        val source = RemoteBirthSource(animalApiService, scope::ranches,
            teamAllowsCapture = { ranchId -> teamRepository.currentAccess().let { it.ranchId == ranchId && it.allows(RanchAction.CAPTURE) } },
            offline = { offlineSource(scope).load() })
        return BirthRepositoryFactory.create(tokenStorage,
            RemoteBirthRepository({ id -> scope.check(); source.load(id).also { scope.check() } }, birthApiService,
                queue = { ranchId, birthId, body -> offlineQueue.enqueue(ranchId, RemoteBirthRepository.ENTITY, birthId, "crear", body) },
                uploader = birthPhotoUploader,
                userId = { tokenStorage.getSession()?.takeUnless { it.isDemo }?.userId },
                // CA-21.4: al registrar el parto se quitan sus avisos de parto (HU-39).
                onSaved = { birth -> birth.breedingEventId?.let { eventId -> alertRunner.cancelForBirth(eventId) {
                    // El parto registrado también sale de la copia sin señal, para que un recorrido
                    // offline no vuelva a avisar "parto no registrado".
                    val ranch = scope.check()
                    val session = requireNotNull(tokenStorage.getSession())
                    check(session.sessionId == ranch.sessionId)
                    alertInputCache.removeBirth(requireNotNull(session.userId), ranch.ranch.ranchId, eventId)
                } } },
                retryLater = { SyncScheduler.request(context) },
                beforeWrite = { scope.check() }),
            // El modo demo (sin servidor) conserva el guardado simulado de HU-25.
            SimulatedBirthRepository({ id -> animalEditorRepository.loadEditor(id).toBirthContext(id) }))
    }

    // HU-38: empadre y diagnóstico de preñez. Necesita señal (el servidor calcula el parto probable) y
    // permiso de captura; al marcar vacía se quitan los avisos de parto de ese empadre (HU-39).
    private val breedingApiService = createService(authenticatedClient, BreedingApiService::class.java)
    val breedingRepository: BreedingRepository get() {
        // Cada carga se liga al rancho activo de ese momento: así "Actualizar" recupera la pantalla
        // después de un cambio de rancho. Guardar y diagnosticar revisan el rancho de la última carga.
        var scope = activeRanch.scope()
        return RemoteBreedingRepository({ id -> readRanchRecords(animalApiService, id) }, breedingApiService,
            { activeRanch.scope().also { scope = it }.ranches() },
            teamAllowsCapture = { ranchId -> teamRepository.currentAccess().let { it.ranchId == ranchId && it.allows(RanchAction.CAPTURE) } },
            session = tokenStorage::getSession, beforeWrite = { scope.check() },
            onEmpty = { id ->
                alertRunner.cancelForBirth(id) {
                    val ranch = scope.check()
                    val session = requireNotNull(tokenStorage.getSession())
                    check(session.sessionId == ranch.sessionId)
                    alertInputCache.removeBirth(requireNotNull(session.userId), ranch.ranch.ranchId, id)
                }
            })
    }

    // HU-27: detalle del parto bloqueado. La foto se baja con la URL firmada (sin la sesión de la API);
    // si todavía no se sube, se muestra la copia que quedó en el celular.
    val birthDetailRepository: BirthDetailRepository get() {
        val scope = activeRanch.scope()
        return RemoteBirthDetailRepository(birthApiService,
            activeRanchId = { scope.check().ranch.ranchId },
            download = { url ->
                withContext(Dispatchers.IO) {
                    storageClient.newCall(Request.Builder().url(url).get().build()).execute().use { response ->
                        if (!response.isSuccessful) throw java.io.IOException("Foto no disponible (${response.code})")
                        val body = response.body ?: throw java.io.IOException("Foto vacía")
                        // La API acepta fotos de hasta 5 MB: algo mayor no es una foto de parto válida.
                        if (body.contentLength() > MAX_BIRTH_PHOTO_BYTES) throw java.io.IOException("Foto demasiado grande")
                        val source = body.source()
                        source.request(MAX_BIRTH_PHOTO_BYTES + 1)
                        if (source.buffer.size > MAX_BIRTH_PHOTO_BYTES) throw java.io.IOException("Foto demasiado grande")
                        source.readByteArray()
                    }
                }
            },
            localPhoto = { photoId -> pendingBirthPhotos.all().firstOrNull { it.photoId == photoId }?.path?.takeIf { java.io.File(it).isFile } })
    }

    /** HU-26: sube las fotos de parto que quedaron pendientes (después de enviar la cola). */
    suspend fun uploadPendingBirthPhotos() {
        tokenStorage.getSession()?.takeUnless { it.isDemo }?.userId?.let { birthPhotoUploader.uploadPending(it) }
    }
    // HU-49: Sábana del rancho activo (HU-14) descargada de GET /ranchos/{id}/sabana (HU-48).
    val connectivity = ConnectivityMonitor(context)
    val sabanaSessionContext = activeRanch.context.map { sabanaContext(it)?.sessionKey }.distinctUntilChanged()
    private val currentSabanaContext: suspend () -> com.arete.app.data.model.SabanaContext? =
        { sabanaContext(activeRanch.current()) }
    val sabanaRepository = SabanaRepositoryFactory.create(tokenStorage,
        RemoteSabanaRepository(createService(authenticatedClient, SabanaApiService::class.java), currentSabanaContext))
    val sabanaFileStore = SabanaFileStore(context.applicationContext, currentSabanaContext)

    // HU-51: los indicadores se leen del rancho de la visita; si el rancho cambia mientras responde, se descartan.
    val indicatorsApiService = createService(authenticatedClient, IndicatorsApiService::class.java)
    val indicatorsRepository get(): IndicatorsRepository {
        val scope = activeRanch.scope()
        val remote = RemoteIndicatorsRepository(indicatorsApiService, scope::ranches)
        return IndicatorsRepository { from, to -> scope.check(); remote.load(from, to).also { scope.check() } }
    }
    // HU-54: la sesión demo conserva el lector simulado; una real lee NFC con QR de respaldo.
    val foregroundActivity = ForegroundActivity()
    private val demoSession = tokenStorage.sessionFlow.map { it?.isDemo == true }
        .stateIn(applicationScope, SharingStarted.Eagerly, false)
    private val readers = SessionLectorArete.forSession({ demoSession.value }, SimulatedLectorArete(),
        NfcLectorArete(context, foregroundActivity::current), QrLectorArete(context, foregroundActivity::current))
    val lectorArete: LectorArete = readers.first
    val lectorRespaldo: LectorArete = readers.second

    // HU-39: avisos locales de parto y destete.
    val alertPresenter = NotificationAlertPresenter(context)
    private val alertInputCache = PreferencesAlertInputCache(context)
    val alertRunner = AlertRunner(
        ScopedAlertDataSource(activeRanch, AlertDataSourceFactory.create(tokenStorage, RemoteAlertDataSource(
            scope = {
                val ranch = activeRanch.current()?.takeUnless { it.isDemo }
                val userId = tokenStorage.getSession()?.takeUnless { it.isDemo }?.userId
                if (ranch != null && userId != null) AlertScope(userId, ranch.ranch.ranchId) else null
            },
            api = createService(authenticatedClient, AlertApiService::class.java),
            cache = alertInputCache,
            pendingWeanings = { userId, ranchId -> pendingWeaningLambs(userId, ranchId) }))),
        PreferencesShownAlertStore(context),
        alertPresenter
    )

    /**
     * Al abrir la app o al iniciar sesión se envía lo que haya quedado pendiente de ese usuario.
     * Al abrir, al iniciar sesión y al cambiar de rancho activo se baja la copia de ese rancho.
     */
    fun startSync() {
        applicationScope.launch {
            tokenStorage.sessionFlow.map { it?.takeUnless { session -> session.isDemo }?.userId }
                .filterNotNull().distinctUntilChanged().collect { SyncScheduler.request(context) }
        }
        applicationScope.launch {
            activeRanch.context.map { it?.takeUnless { ranch -> ranch.isDemo }?.let { ranch -> ranch.sessionId to ranch.ranch.ranchId } }
                .filterNotNull().distinctUntilChanged().collect { downloadActiveRanch() }
        }
    }

    /** Después de enviar la cola, la copia se vuelve a bajar con lo que aplicó el servidor. */
    fun refreshRanchSnapshot() { applicationScope.launch { downloadActiveRanch() } }

    private suspend fun downloadActiveRanch() = snapshotDownload.withLock {
        val ranch = activeRanch.current()?.takeUnless { it.isDemo } ?: return@withLock
        val userId = tokenStorage.getSession()?.takeUnless { it.isDemo }?.userId ?: return@withLock
        // Sin red no pasa nada: se conserva la copia anterior y se intenta en la próxima ocasión.
        try { ranchSnapshots.download(userId, ranch.ranch) } catch (e: CancellationException) { throw e } catch (_: Exception) { }
    }
}

private const val MAX_BIRTH_PHOTO_BYTES = 5L * 1024 * 1024
