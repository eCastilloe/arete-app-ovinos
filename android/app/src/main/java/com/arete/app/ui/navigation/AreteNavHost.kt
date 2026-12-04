package com.arete.app.ui.navigation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import com.arete.app.alerts.WeaningNotificationTarget
import com.arete.app.ui.screens.animal.AnimalEditorScreen
import com.arete.app.ui.screens.animal.AnimalDischargeScreen
import com.arete.app.ui.screens.animal.AnimalWeighingScreen
import com.arete.app.ui.screens.animal.AnimalWeaningScreen
import com.arete.app.data.repository.WeaningResult
import com.arete.app.data.repository.WeighingResult
import androidx.compose.ui.Modifier
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.arete.app.ui.screens.animal.AnimalDetailScreen
import com.arete.app.ui.screens.indicators.IndicatorsScreen
import com.arete.app.ui.screens.birth.BirthWizardScreen
import com.arete.app.ui.screens.breeding.BreedingScreen
import com.arete.app.ui.screens.breeding.DiagnosisScreen
import com.arete.app.ui.screens.birth.BirthDetailScreen
import com.arete.app.ui.screens.team.TeamScreen
import com.arete.app.ui.screens.home.HomeScreen
import com.arete.app.ui.screens.login.LoginScreen
import com.arete.app.ui.screens.inventory.InventoryScreen
import com.arete.app.ui.screens.genealogy.GenealogyScreen
import com.arete.app.ui.screens.sabana.SabanaDestination

@Composable
fun AreteNavHost(isLoggedIn: Boolean?, weaningTarget: WeaningNotificationTarget? = null,
    activeRanchId: String? = null, onWeaningTargetConsumed: () -> Unit = {}) {
    if (isLoggedIn == null) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
        )
        return
    }

    val navController = rememberNavController()
    val startDestination = remember { if (isLoggedIn) AppRoutes.INVENTORY else AppRoutes.LOGIN }
    var wrongRanchNotice by rememberSaveable { mutableStateOf(false) }

    NavHost(navController = navController, startDestination = startDestination) {
        composable(AppRoutes.LOGIN) { LoginScreen() }
        composable(AppRoutes.HOME) {
            HomeScreen(
                onAnimalRead = { animalId ->
                    navController.navigate(AppRoutes.animalDetail(animalId))
                },
                onTeam = { navController.navigate(AppRoutes.TEAM) { launchSingleTop = true } },
                onInventory = { navController.navigate(AppRoutes.INVENTORY) { launchSingleTop = true } },
                onIndicators = { navController.navigate(AppRoutes.INDICATORS) { launchSingleTop = true } },
                onExport = { navController.navigate(AppRoutes.SABANA) { launchSingleTop = true } },
                onBreeding = { navController.navigate(AppRoutes.BREEDING) { launchSingleTop = true } },
                onDiagnosis = { navController.navigate(AppRoutes.DIAGNOSIS) { launchSingleTop = true } }
            )
        }
        // HU-49: generar, guardar y compartir la Sábana del rancho activo.
        composable(AppRoutes.SABANA) { SabanaDestination(onBack = { navController.popBackStack() }) }
        // HU-38: empadre de una o varias hembras y diagnóstico de preñez.
        composable(AppRoutes.BREEDING) { BreedingScreen(onExit = { navController.popBackStack() }) }
        composable(AppRoutes.DIAGNOSIS) { DiagnosisScreen(onBack = { navController.popBackStack() }) }
        composable(AppRoutes.INDICATORS) { IndicatorsScreen(onBack = { navController.popBackStack() }) }
        composable(AppRoutes.TEAM) { TeamScreen(onBack = { navController.popBackStack() }) }
        composable(AppRoutes.INVENTORY) { entry ->
            val refresh by entry.savedStateHandle.getStateFlow("inventoryRefresh", 0L).collectAsState()
            val dischargeSaved by entry.savedStateHandle.getStateFlow("dischargeSaved", false).collectAsState()
            // El aviso de baja se muestra una sola vez: se limpia al salir del inventario.
            fun clearDischargeNotice() { entry.savedStateHandle["dischargeSaved"] = false }
            InventoryScreen(onHome = { navController.navigate(AppRoutes.HOME) { popUpTo(navController.graph.id) { inclusive = true }; launchSingleTop = true } },
                onAdd = { clearDischargeNotice(); navController.navigate(AppRoutes.animalEditor()) },
                onOpen = { id -> clearDischargeNotice(); navController.navigate(AppRoutes.animalDetail(id)) }, refreshKey = refresh,
                dischargeSaved = dischargeSaved)
        }
        // Baja lógica (HU-22): al guardar regresa al inventario y avisa que la baja quedó registrada.
        composable(
            AppRoutes.ANIMAL_DISCHARGE,
            arguments = listOf(navArgument(AppRoutes.ARG_ANIMAL_ID) { type = NavType.StringType })
        ) {
            AnimalDischargeScreen(onBack = { navController.popBackStack() }, onSaved = {
                navController.navigate(AppRoutes.INVENTORY) {
                    popUpTo(navController.graph.id) { inclusive = true }
                    launchSingleTop = true
                }
                navController.currentBackStackEntry?.savedStateHandle?.set("dischargeSaved", true)
            })
        }
        // Ficha del animal (HU-20). La abren el inventario y "Leer arete" (HU-53) por la misma ruta.
        composable(
            route = AppRoutes.ANIMAL_DETAIL,
            arguments = listOf(navArgument(AppRoutes.ARG_ANIMAL_ID) { type = NavType.StringType })
        ) { entry ->
            val refresh by entry.savedStateHandle.getStateFlow("detailRefresh", 0L).collectAsState()
            // HU-34: aviso del pesaje recién guardado, que deja la pantalla "Pesar" al regresar.
            val weighingNotice by entry.savedStateHandle.getStateFlow<String?>("weighingNotice", null).collectAsState()
            val backLabel = remember {
                when (navController.previousBackStackEntry?.destination?.route) {
                    AppRoutes.HOME -> "Volver a Inicio"
                    AppRoutes.GENEALOGY -> "Volver a la familia"
                    else -> "Volver al inventario"
                }
            }
            AnimalDetailScreen(onBack = { navController.popBackStack() },
                onHome = { navController.navigate(AppRoutes.HOME) { popUpTo(navController.graph.id) { inclusive = true }; launchSingleTop = true } },
                onEdit = { id -> navController.navigate(AppRoutes.animalEditor(id)) },
                onDischarge = { id -> navController.navigate(AppRoutes.animalDischarge(id)) },
                onGenealogy = { id -> navController.navigate(AppRoutes.genealogy(id)) },
                onBirth = { id -> navController.navigate(AppRoutes.birthWizard(id)) },
                onWeigh = { id -> entry.savedStateHandle["weighingNotice"] = null; navController.navigate(AppRoutes.animalWeighing(id)) },
                onWean = { id -> entry.savedStateHandle["weighingNotice"] = null; navController.navigate(AppRoutes.animalWeaning(id)) },
                notice = weighingNotice, refreshKey = refresh, backLabel = backLabel)
        }
        // HU-34: al guardar regresa a la ficha, la recarga y avisa si el pesaje quedó en el celular.
        composable(AppRoutes.ANIMAL_WEIGHING,
            arguments = listOf(navArgument(AppRoutes.ARG_ANIMAL_ID) { type = NavType.StringType })) {
            AnimalWeighingScreen(onBack = { navController.popBackStack() }, onSaved = { result ->
                navController.previousBackStackEntry?.savedStateHandle?.let { detail ->
                    detail["weighingNotice"] = if (result == WeighingResult.SAVED_OFFLINE)
                        "Pesaje guardado en el celular; se enviará cuando haya señal." else "Pesaje guardado."
                    detail["detailRefresh"] = System.nanoTime()
                }
                navController.popBackStack()
            })
        }
        // HU-35: al confirmar regresa a la ficha, la recarga y avisa el resultado (o si quedó en el celular).
        composable(AppRoutes.ANIMAL_WEANING,
            arguments = listOf(navArgument(AppRoutes.ARG_ANIMAL_ID) { type = NavType.StringType })) {
            AnimalWeaningScreen(onBack = { navController.popBackStack() }, onSaved = { result ->
                navController.previousBackStackEntry?.savedStateHandle?.let { detail ->
                    detail["weighingNotice"] = when (result) {
                        WeaningResult.SAVED_OFFLINE -> "Destete guardado en el celular; se enviará cuando haya señal."
                        WeaningResult.SENT_MOTHER_MAINTENANCE -> "Destete confirmado. La madre pasó a Mantenimiento."
                        WeaningResult.SENT -> "Destete confirmado."
                    }
                    detail["detailRefresh"] = System.nanoTime()
                }
                navController.popBackStack()
            })
        }
        // Asistente de parto (HU-25): al terminar regresa a la ficha de la madre y la recarga.
        composable(AppRoutes.BIRTH_WIZARD,
            arguments = listOf(navArgument(AppRoutes.ARG_ANIMAL_ID) { type = NavType.StringType })) {
            BirthWizardScreen(onExit = { navController.popBackStack() }, onDone = { savedBirthId ->
                navController.previousBackStackEntry?.savedStateHandle?.set("detailRefresh", System.nanoTime())
                navController.popBackStack()
                // HU-26/27: guardado en el servidor → se abre su detalle bloqueado.
                savedBirthId?.let { navController.navigate(AppRoutes.birthDetail(it)) }
            })
        }
        // Detalle de parto bloqueado (HU-27): solo lectura, sin editar ni borrar (CA-06.4).
        composable(AppRoutes.BIRTH_DETAIL,
            arguments = listOf(navArgument(AppRoutes.ARG_BIRTH_ID) { type = NavType.StringType })) {
            BirthDetailScreen(onBack = { navController.popBackStack() },
                onAnimal = { id -> navController.navigate(AppRoutes.animalDetail(id)) { launchSingleTop = true } })
        }
        composable(AppRoutes.ANIMAL_EDITOR, arguments = listOf(navArgument("animalId") { defaultValue = "" })) {
            val backLabel = remember {
                if (navController.previousBackStackEntry?.destination?.route == AppRoutes.ANIMAL_DETAIL)
                    "Volver a la ficha" else "Volver al inventario"
            }
            AnimalEditorScreen(onBack = { navController.popBackStack() }, onSaved = {
                runCatching { navController.getBackStackEntry(AppRoutes.INVENTORY) }.getOrNull()?.savedStateHandle?.set("inventoryRefresh", System.nanoTime())
                navController.previousBackStackEntry?.savedStateHandle?.set("detailRefresh", System.nanoTime())
                navController.popBackStack()
            }, backLabel = backLabel)
        }
        composable(AppRoutes.GENEALOGY,
            arguments = listOf(navArgument(AppRoutes.ARG_ANIMAL_ID) { type = NavType.StringType })) {
            GenealogyScreen(onBack = { navController.popBackStack() },
                onAnimalClick = { id -> navController.navigate(AppRoutes.animalDetail(id)) { launchSingleTop = true } },
                onBirthClick = { id -> navController.navigate(AppRoutes.birthDetail(id)) })
        }
    }

    // Guardia de sesión: solo actúa si la pantalla actual no corresponde a la sesión.
    // Con sesión, cualquier pantalla menos el login es válida (inicio, ficha, …).
    LaunchedEffect(isLoggedIn, weaningTarget, activeRanchId) {
        val currentRoute = navController.currentDestination?.route
        val needsRedirect = if (isLoggedIn) {
            currentRoute == AppRoutes.LOGIN
        } else {
            currentRoute != AppRoutes.LOGIN
        }
        if (needsRedirect) {
            val target = if (isLoggedIn) AppRoutes.INVENTORY else AppRoutes.LOGIN
            navController.navigate(target) {
                popUpTo(navController.graph.id) { inclusive = true }
                launchSingleTop = true
            }
        }
        // CA-11.4: después del login y de cargar el rancho, abre el destete de la cría del aviso.
        // La ficha y el repositorio revalidan animal, sesión y permiso de captura.
        // Se apila encima de lo que esté abierto: limpiar la pila perdería un asistente a medias
        // o cancelaría un guardado en curso. Atrás regresa a donde estaba el usuario.
        if (isLoggedIn && activeRanchId != null && weaningTarget != null) {
            if (weaningTarget.belongsTo(activeRanchId)) {
                val weaningRoute = AppRoutes.animalWeaning(weaningTarget.animalId)
                val alreadyOpen = navController.currentBackStackEntry?.let { entry ->
                    entry.destination.route == AppRoutes.ANIMAL_WEANING &&
                        entry.arguments?.getString(AppRoutes.ARG_ANIMAL_ID) == weaningTarget.animalId
                } == true
                if (!alreadyOpen) {
                    navController.navigate(AppRoutes.animalDetail(weaningTarget.animalId))
                    navController.navigate(weaningRoute)
                }
            } else wrongRanchNotice = true
            onWeaningTargetConsumed()
        }
    }
    if (wrongRanchNotice) AlertDialog(onDismissRequest = { wrongRanchNotice = false },
        title = { Text("Aviso de otro rancho") },
        text = { Text("Este aviso no corresponde al rancho activo. Elige el rancho del aviso y abre la ficha de la cría.") },
        confirmButton = { TextButton(onClick = { wrongRanchNotice = false }, Modifier.heightIn(min = 56.dp)) { Text("Entendido") } })
}
