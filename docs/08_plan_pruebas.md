# 08 — Plan de pruebas y matriz de trazabilidad

**HU-60** · Sprint 2 · E10 Calidad y documentación · Responsable: Max (Maximiliano Pérez Limón)
Actualizado el 03/12/2026. Fuentes: [02_SRS.md](02_SRS.md) (v1.1), [04_product_backlog.md](04_product_backlog.md), `api/tests/`, `android/app/src/test` y `android/app/src/androidTest`.

## 1. Objetivo

Demostrar que cada requisito **Must** y **Should** del SRS tiene al menos una historia de usuario y un caso de prueba, y dejar escrito cómo se prueba, con qué datos y qué resultado se espera. Este documento es la entrada de **HU-61** (verificación de QA).

## 2. Alcance

| Incluye | No incluye |
| --- | --- |
| RF-01 a RF-08, RF-10, RF-11, RF-13 a RF-17, RF-19 a RF-21 (Must y Should) | Requisitos Could/Won't del SRS |
| RNF-01 a RNF-06 | Pruebas de carga más allá de RNF-01 |
| Backend FastAPI, panel web de la Asociación y app Android | Lector NFC/BLE físico (se prueba con `LectorArete` simulado) |

## 3. Estrategia

| Nivel | Herramienta | Dónde corre | Quién |
| --- | --- | --- | --- |
| Unitarias y de API (backend) | `pytest` (`api/tests/`) | GitHub Actions `pruebas-backend.yml` (PostgreSQL 17) en cada PR, y local contra la rama de desarrollo de Neon | Autor del PR |
| Unitarias Android | JUnit + coroutines-test (`android/app/src/test`) | Android Studio o `./gradlew testDebugUnitTest` | Autor del PR |
| Instrumentadas Android (UI) | Compose UI Test (`android/app/src/androidTest`) | Emulador o teléfono: `./gradlew connectedDebugAndroidTest` | Autor del PR / QA |
| Manuales y de aceptación | Guías `docs/hu*_pruebas_locales.md`, `docs/hu*_validacion.md`, `docs/hu58_demo_y_cierre.md` | Emulador, nube de producción | QA (Max) + stakeholder |

Todavía **no hay CI para Android**: esas pruebas se corren a mano antes de fusionar. Es el riesgo principal del plan (ver §8).

## 4. Ambiente y datos de prueba

- **Backend:** Python 3.12, `pip install -r api/requirements-dev.txt`, variables en `api/.env` (nunca se suben al repo, CA-N02.4).
- **BD:** PostgreSQL 17 en CI; rama de desarrollo de Neon en local. Datos semilla: `docs/06_datos_semilla.md` y `test_hu45_semilla*.py`.
- **Android:** emulador API 26 con 2 GB de RAM (el del DoD y el `minSdk` de la app; también sirve para RNF-01), `LectorArete` simulado.
- **Indicadores:** dataset oficial de HU-46 (`docs/HU-46_caso_prueba_indicadores.xlsx`, 13 hembras / 16 crías).
- **Zona horaria:** America/Mexico_City (hora de Jalisco), usada por alertas y Sábana.

## 5. Criterios de entrada y salida

**Entrada:** la HU está en *Code Review*, la rama compila y el PR enlaza la tarjeta de Trello.

**Salida (para mover a *Hecho*):**
1. `pytest` del backend en verde en el PR (check obligatorio `pytest (api)`).
2. Pruebas Android de la HU corridas y en verde (captura o log en el PR).
3. Cada CA de la HU marcado ✅ en la matriz §6.
4. Ningún defecto abierto de severidad alta.

## 6. Matriz de trazabilidad (requisito → HU → casos → resultado)

Cada caso **CP-xx.y** prueba el criterio **CA-xx.y** del SRS. El detalle de cada caso está en §7.

| Requisito | Nombre | Prioridad | Historias | Casos | CA validados | Estado |
| --- | --- | --- | --- | --- | --- | --- |
| RF-01 | Autenticación segura | Must | HU-07, HU-08 | CP-01.1 … CP-01.4 | 4/4 | ✅ Cubierto |
| RF-02 | Administración de ranchos y usuarios | Must | HU-09, HU-16 | CP-02.1 … CP-02.3 | 3/3 | ✅ Cubierto |
| RF-03 | Selector de rancho activo | Must | HU-13, HU-14, HU-16 | CP-03.1 … CP-03.3 | 2/3 | ⏳ Parcial |
| RF-04 | Permisos de encargados (cuentas rama) y aislamiento por rancho | Must | HU-10, HU-11, HU-12, HU-48 | CP-04.1 … CP-04.4 | 4/4 | ✅ Cubierto |
| RF-05 | Ficha individual del animal | Must | HU-17, HU-19, HU-20 | CP-05.1 … CP-05.5 | 5/5 | ✅ Cubierto |
| RF-16 | Inventario por apartados | Must | HU-17, HU-18 | CP-16.1 … CP-16.3 | 1/3 | ⏳ Parcial |
| RF-17 | Bajas lógicas | Must | HU-21, HU-22, HU-50 | CP-17.1 … CP-17.4 | 4/4 | ✅ Cubierto |
| RF-20 | Navegación genealógica (parcial) | Should | HU-23 | CP-20.1 … CP-20.3 | 1/3 | ⏳ Parcial |
| RF-06 | Registro de partos con foto y candado de 30 días | Must | HU-05, HU-24, HU-25, HU-26, HU-27, HU-44 | CP-06.1 … CP-06.6 | 6/6 | ✅ Cubierto |
| RF-07 | Alta extemporánea y corrección de partos por la Asociación | Must | HU-27, HU-28, HU-29, HU-30 | CP-07.1 … CP-07.4 | 4/4 | ✅ Cubierto |
| RF-19 | Auditoría de correcciones | Must | HU-31, HU-32 | CP-19.1 … CP-19.3 | 3/3 | ✅ Cubierto |
| RF-08 | Registro de pesajes y destete | Must | HU-33, HU-34, HU-35 | CP-08.1 … CP-08.4 | 4/4 | ✅ Cubierto |
| RF-15 | Cálculos derivados: edad, GDP y circunferencia testicular | Must | HU-20, HU-34, HU-36 | CP-15.1 … CP-15.3 | 2/3 | ⏳ Parcial |
| RF-11 | Alerta de destete | Should | HU-35, HU-39 | CP-11.1 … CP-11.4 | 0/4 | ⏳ Parcial |
| RF-21 | Eventos reproductivos y alerta de parto próximo | Should | HU-32, HU-37, HU-38, HU-39, HU-40 | CP-21.1 … CP-21.6 | 3/6 | ⏳ Parcial |
| RF-10 | Indicadores productivos esenciales (parcial) | Should | HU-45, HU-46, HU-50, HU-51 | CP-10.1 … CP-10.4 | 2/4 | ⏳ Parcial |
| RF-13 | Exportación de la Sábana (.xlsx) | Must | HU-45, HU-47, HU-48, HU-49 | CP-13.1 … CP-13.5 | 5/5 | ✅ Cubierto |
| RF-14 | Captura offline con sincronización idempotente | Should | HU-41, HU-42, HU-43, HU-44 | CP-14.1 … CP-14.5 | 2/5 | ⏳ Parcial |
| RNF-01 | Rendimiento en Android de gama media/baja | Must | HU-04, HU-18, HU-25, HU-56 | CP-N01.1 … CP-N01.3 | 0/3 | ❌ Con huecos |
| RNF-02 | Seguridad y aislamiento | Must | HU-03, HU-05, HU-10, HU-15 | CP-N02.1 … CP-N02.4 | 4/4 | ✅ Cubierto |
| RNF-03 | Mantenibilidad y escalabilidad | Must | HU-01, HU-03, HU-04, HU-06, HU-53, HU-55 | CP-N03.1 … CP-N03.4 | 3/4 | ⏳ Parcial |
| RNF-04 | Usabilidad en campo | Must | HU-04, HU-08, HU-25, HU-34, HU-51, HU-56, HU-57 | CP-N04.1 … CP-N04.4 | 0/4 | ❌ Con huecos |
| RNF-05 | Despliegue en la nube a costo cero | Must | HU-02, HU-03, HU-56, HU-58 | CP-N05.1 … CP-N05.3 | 1/3 | ⏳ Parcial |
| RNF-06 | Integridad y trazabilidad de datos | Must | HU-02, HU-06, HU-55, HU-58 | CP-N06.1 … CP-N06.3 | 2/3 | ⏳ Parcial |

**Resumen (94 casos, al 03/12/2026):** ✅ 65 pasaron o están validados · ⏳ 20 automatizados en Android sin corrida registrada · ⏳ 6 pendientes de la demo, del asesor, de la decisión D-05 o de medir en dispositivo · ❌ 3 sin prueba todavía.

**Criterio 1 de HU-60:** los 24 requisitos Must/Should tienen al menos una historia y al menos un caso de prueba. Los huecos de abajo son casos **diseñados** pero aún no ejecutados.

### Resultados de referencia

| Corrida | Fecha | Resultado |
| --- | --- | --- |
| Backend completo `python -m pytest -q` (local, rama dev de Neon) | 02/12/2026 | **711 passed** en 539 s |
| `test_hu55_reglas_negocio.py` (RN-03 a RN-09) | 02/12/2026 | 8 passed |
| Android unitarias e instrumentadas | — | Pendiente de corrida registrada (HU-61) |

## 7. Casos de prueba

Formato: **Datos de prueba** = el "Dado" del criterio; **Pasos** = el "Cuando"; **Resultado esperado** = el "Entonces". La columna *Prueba* dice qué archivo lo automatiza (`archivo::función`) o qué guía manual se sigue.

En los casos **Auto API + Auto Android**, ✅ *Pasó* se refiere a la parte de API (corre en CI). La parte Android se corre en HU-61 junto con los demás ⏳ *Correr en Android*.

### RF-01 — Autenticación segura

| Caso | Datos de prueba | Pasos | Resultado esperado | Tipo | Prueba | Resultado |
| --- | --- | --- | --- | --- | --- | --- |
| **CP-01.1** | Dado un usuario registrado con credenciales válidas | Cuando inicia sesión en la app o en el panel web | Recibe un JWT y entra a la pantalla principal de su rol | Auto API | API: test_auth::test_login_valido_da_access_y_refresh | ✅ Pasó |
| **CP-01.2** | Dado un usuario que escribe una contraseña incorrecta | Cuando intenta iniciar sesión | El sistema muestra "Usuario o contraseña incorrectos" sin indicar cuál de los dos falló | Auto API | API: test_auth::test_password_y_correo_incorrectos_mismo_mensaje | ✅ Pasó |
| **CP-01.3** | Dado un registro de usuario en la BD | Cuando se inspecciona la columna de contraseña | Contiene un hash y nunca el texto plano | Auto API | API: test_auth::test_hash_no_es_texto_plano | ✅ Pasó |
| **CP-01.4** | Dado un JWT expirado o alterado | Cuando se usa en cualquier endpoint protegido | La API responde 401 y la app regresa al login | Auto API | API: test_auth::test_token_expirado_da_401; test_auth::test_token_alterado_da_401 | ✅ Pasó |

### RF-02 — Administración de ranchos y usuarios

| Caso | Datos de prueba | Pasos | Resultado esperado | Tipo | Prueba | Resultado |
| --- | --- | --- | --- | --- | --- | --- |
| **CP-02.1** | Dado un usuario Asociación | Cuando registra un rancho con nombre, domicilio y propietario | El rancho queda guardado y vinculado a su asociación | Auto API | API: test_hu09_ranchos::test_asociacion_crea_rancho_ligado_a_su_asociacion | ✅ Pasó |
| **CP-02.2** | Dado un rancho recién creado | Cuando la Asociación crea la cuenta del Productor | El Productor puede iniciar sesión y solo ve ese rancho | Auto API | API: test_hu09_ranchos::test_productor_creado_inicia_sesion_y_solo_ve_su_rancho; test_hu11_encargados::test_productor_crea_encargado_y_este_inicia_sesion | ✅ Pasó |
| **CP-02.3** | Dado un Productor o Encargado | Cuando intenta crear un rancho por la API | Recibe 403 | Auto API | API: test_hu09_ranchos::test_productor_y_encargado_no_pueden_crear_ranchos | ✅ Pasó |

### RF-03 — Selector de rancho activo

| Caso | Datos de prueba | Pasos | Resultado esperado | Tipo | Prueba | Resultado |
| --- | --- | --- | --- | --- | --- | --- |
| **CP-03.1** | Dado un usuario Asociación con 3 ranchos afiliados | Cuando abre el selector | Ve los 3 ranchos y puede buscarlos por nombre | Auto API + Auto Android | API: test_hu16_panel::test_login_listado_selector_y_persistencia; test_hu16_panel::test_tecnico_solo_ve_los_ranchos_de_su_asociacion<br>Android: androidTest/RanchSelectorTest · searchEmptyCancelChangeReloadAndReturnFromHome | ✅ Pasó |
| **CP-03.2** | Dado que la Asociación elige el rancho R2 | Cuando abre inventario, partos o Sábana | Solo ve datos de R2 y el nombre de R2 aparece siempre visible en la cabecera | Auto API + Auto Android + Manual | API: test_hu16_panel::test_cambiar_rancho_regresa_a_la_pantalla_de_origen<br>Android: test/ActiveRanchTest · con B activo inventario ficha y equipo usan B<br>Manual: docs/hu14_pruebas_locales.md | ✅ Pasó |
| **CP-03.3** | Dado un Productor de un solo rancho | Cuando entra a la app | No ve el selector | Auto Android | Android: androidTest/RanchSelectorTest · oneProducerAndSingleNameHideSelector; test/ActiveRanchTest · un productor con uno y un encargado no ven selector | ⏳ Correr en Android |

### RF-04 — Permisos de encargados (cuentas rama) y aislamiento por rancho

| Caso | Datos de prueba | Pasos | Resultado esperado | Tipo | Prueba | Resultado |
| --- | --- | --- | --- | --- | --- | --- |
| **CP-04.1** | Dado un Productor | Cuando crea un Encargado con permisos de *lectura* y *captura* | El Encargado puede ver el inventario y registrar pesajes, pero no ve las opciones de editar animales ni de exportar | Auto API | API: test_hu10_yo::test_encargado_recibe_sus_permisos_reales; test_hu11_encargados::test_lectura_y_captura_sin_editar_ni_exportar | ✅ Pasó |
| **CP-04.2** | Dado un Encargado sin permiso de *exportación* | Cuando llama directamente al endpoint de la Sábana | La API responde 403 | Auto API | API: test_hu10_aislamiento::test_encargado_sin_permiso_de_exportar_da_403; test_hu11_encargados::test_encargado_sin_exportar_da_403; test_hu48_exportar_sabana::test_encargado_sin_permiso_de_exportacion_recibe_403 | ✅ Pasó |
| **CP-04.3** | Dado un usuario del rancho R1 | Cuando solicita por la API un animal del rancho R2 (alterando el ID o el rancho en la petición) | La API responde 404 y no revela datos de R2 | Auto API | API: test_hu10_aislamiento::test_animal_de_otro_rancho_da_404_sin_datos; test_hu11_encargados::test_productor_de_otro_rancho_da_404; test_hu17_animales::test_otro_rancho_no_ve_ni_edita_ni_crea (+1) | ✅ Pasó |
| **CP-04.4** | Dado un Productor que revoca un permiso | Cuando el Encargado hace su siguiente petición | El servidor ya aplica el permiso revocado | Auto API | API: test_hu10_aislamiento::test_permiso_revocado_aplica_en_la_siguiente_peticion; test_hu10_yo::test_membresia_inactiva_no_aparece; test_hu11_encargados::test_revocar_aplica_en_la_siguiente_peticion | ✅ Pasó |

### RF-05 — Ficha individual del animal

| Caso | Datos de prueba | Pasos | Resultado esperado | Tipo | Prueba | Resultado |
| --- | --- | --- | --- | --- | --- | --- |
| **CP-05.1** | Dado un Productor | Cuando da de alta una hembra por compra con folio, raza, color y fecha de nacimiento | El animal aparece en el apartado Hembras con situación "Activo" y un ID interno asignado | Auto API | API: test_hu17_animales::test_alta_hembra_por_compra_queda_activa | ✅ Pasó |
| **CP-05.2** | Dado un rancho donde ya existe el folio "79" | Cuando se intenta registrar otro animal con folio "79" en el mismo rancho | El sistema lo rechaza; en otro rancho, el mismo folio se acepta (RN-08) | Auto API | API: test_hu17_animales::test_folio_repetido_en_el_mismo_rancho_se_rechaza; test_hu17_animales::test_mismo_folio_en_otro_rancho_se_acepta | ✅ Pasó |
| **CP-05.3** | Dado un chip SINIIGA que no empieza con "484" o no tiene entre 10 y 15 dígitos | Cuando se guarda | El sistema muestra un error de formato | Auto API | API: test_hu17_animales::test_siniiga_mal_formado_se_rechaza; test_hu17_animales::test_siniiga_invalido_por_api_da_422 | ✅ Pasó |
| **CP-05.4** | Dado el selector de madre | Cuando se despliega | Solo lista hembras del rancho e incluye las opciones "Externa" y "Desconocida"; lo mismo aplica al selector de semental con machos | Auto API + Auto Android | API: test_hu17_animales::test_progenitores_del_rancho_y_externos<br>Android: androidTest/AnimalEditorScreenTest · selectorsShowCorrectParentsExternalAndUnknownAndBreedCatalog; test/AnimalFormTest · parentSelectionExcludes… | ✅ Pasó |
| **CP-05.5** | Dada una ficha | Cuando se muestra | El color de fondo es rosa para hembras y azul para machos, siempre acompañado del texto o icono del sexo | Auto Android + Manual | Android: androidTest/AnimalDetailScreenTest · femaleHasAgeLabelPinkHeader… / maleHasBlueHeader…<br>Manual: docs/hu20_pruebas_locales.md | ✅ Validado |

### RF-16 — Inventario por apartados

| Caso | Datos de prueba | Pasos | Resultado esperado | Tipo | Prueba | Resultado |
| --- | --- | --- | --- | --- | --- | --- |
| **CP-16.1** | Dado un rancho con 40 hembras, 2 sementales y 25 crías activas | Cuando se abre el inventario | Cada pestaña muestra su conteo correcto (40 / 2 / 25) | Auto Android | Android: test/InventoryTest · countsMatchAcceptanceExample; androidTest/InventoryScreenTest · categoriesCountsWeightsAndBajas… | ⏳ Correr en Android |
| **CP-16.2** | Dado el inventario | Cuando se busca "AIR-2253" | Aparece la ficha que coincide en un máximo de 1 segundo | Auto Android | Android: androidTest/InventoryScreenTest · thousandAnimalsCanScrollAndSearchInUnderOneSecond | ⏳ Correr en Android |
| **CP-16.3** | Dado un animal dado de baja | Cuando se consulta el inventario | No aparece en las pestañas de activos, pero sí en el filtro "Bajas" | Auto Android + Manual | Android: test/InventoryTest · inactiveAnimalsAreOnlyFoundInBajasIncludingTransfers<br>Manual: docs/hu18_pruebas_locales.md | ✅ Validado |

### RF-17 — Bajas lógicas

| Caso | Datos de prueba | Pasos | Resultado esperado | Tipo | Prueba | Resultado |
| --- | --- | --- | --- | --- | --- | --- |
| **CP-17.1** | Dado un animal activo | Cuando se registra su baja por muerte con fecha y causa | Su situación cambia a "Muerto" y sale del inventario activo | Auto API | API: test_hu21_bajas::test_muerte_con_fecha_y_causa_es_valida; test_hu21_bajas::test_baja_por_muerte_cambia_la_situacion_y_sale_del_inventario | ✅ Pasó |
| **CP-17.2** | Dado un animal dado de baja | Cuando se busca en la BD | El registro sigue existiendo con su historial completo | Auto API | API: test_hu21_bajas::test_el_animal_dado_de_baja_conserva_todo_su_historial | ✅ Pasó |
| **CP-17.3** | Dado cualquier rol | Cuando intenta borrar un animal por la API (DELETE) | La operación no existe o responde 405/403 | Auto API | API: test_hu15_autorizacion::test_delete_de_animal_no_existe; test_hu17_animales::test_no_existe_delete; test_hu21_bajas::test_delete_del_animal_responde_405_y_no_lo_borra (+1) | ✅ Pasó |
| **CP-17.4** | Dada una cría muerta antes del destete | Cuando se calculan los indicadores | Cuenta en la mortalidad nacimiento–destete (RF-10) | Auto API | API: test_hu50_indicadores::test_ca_17_4_una_cria_muerta_antes_del_destete_cuenta_en_la_mortalidad; test_hu50_indicadores::test_caso_ca_10_1_de_punta_a_punta_y_cria_muerta_antes_del_destete | ✅ Pasó |

### RF-20 — Navegación genealógica (parcial)

| Caso | Datos de prueba | Pasos | Resultado esperado | Tipo | Prueba | Resultado |
| --- | --- | --- | --- | --- | --- | --- |
| **CP-20.1** | Dada la ficha de una cría con madre y semental del rancho | Cuando se toca "Madre" o "Semental" | Se abre la ficha correspondiente | Auto API + Auto Android + Manual | API: test_hu23_genealogia<br>Android: androidTest/GenealogyScreenTest · localMotherAndStudOpenTheCorrectAnimalIds<br>Manual: docs/hu23_validacion.md | ✅ Pasó |
| **CP-20.2** | Dada la ficha de una hembra con 3 partos | Cuando se abre "Crías" | Se listan todas sus crías agrupadas por parto, incluidas las dadas de baja | Auto Android | Android: androidTest/GenealogyScreenTest · threeBirthsKeepSoldAndDeadChildren… | ⏳ Correr en Android |
| **CP-20.3** | Dado un progenitor "Externo" o "Desconocido" | Cuando se muestra | Aparece como texto sin enlace | Auto Android | Android: androidTest/GenealogyScreenTest · externalAndUnknownParentsArePlainTextWithoutLinks | ⏳ Correr en Android |

### RF-06 — Registro de partos con foto y candado de 30 días

| Caso | Datos de prueba | Pasos | Resultado esperado | Tipo | Prueba | Resultado |
| --- | --- | --- | --- | --- | --- | --- |
| **CP-06.1** | Dada una hembra activa del rancho | Cuando el Productor registra un parto con fecha dentro del mes en curso, 2 crías con sus datos y una foto | Se crea el parto, se crean 2 crías vinculadas a la madre (y al semental, si se indicó), el tipo de parto se calcula como "Gemelar" y el parto queda **bloqueado** | Auto API + Auto Android | API: test_hu24_partos::test_parto_gemelar_queda_bloqueado<br>Android: test/BirthFormTest | ✅ Pasó |
| **CP-06.2** | Dado el 1 de octubre | Cuando se intenta registrar un parto con fecha de septiembre | El sistema lo rechaza con el mensaje "Fuera de la ventana de registro: solicita el alta a la Asociación" | Auto API + Auto Android | API: test_hu24_partos::test_parto_de_mes_cerrado_da_409<br>Android: test/BirthFormTest | ✅ Pasó |
| **CP-06.3** | Dado el formulario de parto | Cuando no se adjunta foto | El botón Guardar permanece deshabilitado y la API rechaza la petición sin foto | Auto API + Auto Android | API: test_hu24_partos::test_sin_foto_se_rechaza; test_hu24_partos::test_sin_foto_por_api_da_422<br>Android: androidTest/BirthWizardScreenTest; test/BirthFormTest (+1) | ✅ Pasó |
| **CP-06.4** | Dado un parto guardado | Cuando el Productor o el Encargado abren su detalle | No ven opciones de editar ni borrar, y cualquier PUT/DELETE a la API responde 403 | Auto API + Auto Android | API: test_hu24_partos::test_parto_guardado_no_se_edita_ni_se_borra; test_hu28_correcciones::test_el_productor_sigue_sin_poder_editar_el_parto<br>Android: androidTest/BirthDetailScreenTest | ✅ Pasó |
| **CP-06.5** | Dado que se selecciona un macho o un animal dado de baja como madre, o una fecha futura | Cuando se intenta guardar | El sistema lo rechaza con un mensaje claro | Auto API + Auto Android | API: test_hu24_partos::test_fecha_futura_se_rechaza; test_hu24_partos::test_madre_macho_se_rechaza<br>Android: androidTest/BirthWizardScreenTest; test/BirthFormTest (+1) | ✅ Pasó |
| **CP-06.6** | Dado un parto con 6 crías de las cuales 2 nacieron muertas | Cuando se guarda | Se crean 6 registros de cría (2 con baja por muerte) y el resumen muestra "4 crías vivas — elegibles para arete SINIIGA" | Auto API + Auto Android | API: test_hu24_partos::test_crias_muertas_y_resumen_siniiga<br>Android: androidTest/BirthWizardScreenTest; test/BirthFormTest | ✅ Pasó |

### RF-07 — Alta extemporánea y corrección de partos por la Asociación

| Caso | Datos de prueba | Pasos | Resultado esperado | Tipo | Prueba | Resultado |
| --- | --- | --- | --- | --- | --- | --- |
| **CP-07.1** | Dado un parto bloqueado con 3 crías | Cuando la Asociación lo corrige a 2 crías con motivo "error de dedo" y foto | El parto muestra 2 crías, la cría eliminada queda anulada (no borrada) y se genera un registro de auditoría (RF-19) | Auto API + Manual | API: test_hu28_correcciones::test_quitar_una_cria_es_un_cambio_valido; test_hu28_correcciones::test_parto_de_3_crias_se_corrige_a_2_y_la_tercera_queda_anulada<br>Manual: docs/hu28_correccion_partos.md | ✅ Pasó |
| **CP-07.2** | Dado el formulario de corrección | Cuando falta el motivo o la foto | No se permite guardar | Auto API | API: test_hu28_correcciones::test_sin_motivo_o_motivo_corto_se_rechaza; test_hu28_correcciones::test_sin_foto_se_rechaza; test_hu29_alta_extemporanea::test_motivo_corto_se_rechaza (+2) | ✅ Pasó |
| **CP-07.3** | Dado un parto de un mes cerrado | Cuando la Asociación lo da de alta con foto y motivo | Se registra con la marca "Alta extemporánea" visible en el detalle y en la auditoría | Auto API | API: test_hu29_alta_extemporanea::test_tecnico_da_de_alta_parto_de_mes_cerrado | ✅ Pasó |
| **CP-07.4** | Dado un Productor | Cuando intenta acceder a la pantalla o al endpoint de corrección | Recibe 403 | Auto API | API: test_hu28_correcciones::test_productor_y_encargado_reciben_403; test_hu29_alta_extemporanea::test_productor_recibe_403 | ✅ Pasó |

### RF-19 — Auditoría de correcciones

| Caso | Datos de prueba | Pasos | Resultado esperado | Tipo | Prueba | Resultado |
| --- | --- | --- | --- | --- | --- | --- |
| **CP-19.1** | Dada una corrección realizada | Cuando se abre la bitácora del parto | Se ven los valores anteriores y nuevos, el motivo, la foto, quién aprobó y la fecha | Auto API | API: test_hu31_bitacora::test_returns_original_final_reason_actor_and_photo_without_modifying_snapshots; test_hu31_bitacora_bd::test_productor_y_tecnico_consultan_alta_con_aprobador_y_evidencia | ✅ Pasó |
| **CP-19.2** | Dado cualquier rol | Cuando intenta modificar o borrar un registro de auditoría por la API | La operación no existe o responde 403 | Auto API | API: test_hu31_bitacora::test_audit_has_no_mutation_methods; test_hu31_bitacora_bd::test_no_hay_escritura_en_bitacora_y_el_historial_permanece | ✅ Pasó |
| **CP-19.3** | Dadas dos correcciones sucesivas sobre el mismo parto | Cuando se consulta la bitácora | Aparecen ambas en orden cronológico y el valor original sigue siendo recuperable | Auto API | API: test_hu31_bitacora_bd::test_dos_correcciones_conservan_original_y_orden_y_paginacion | ✅ Pasó |

### RF-08 — Registro de pesajes y destete

| Caso | Datos de prueba | Pasos | Resultado esperado | Tipo | Prueba | Resultado |
| --- | --- | --- | --- | --- | --- | --- |
| **CP-08.1** | Dada una cría activa | Cuando se registra un pesaje tipo "120 días" de 28.5 kg | Aparece en su historial de pesos y en la columna I de la Sábana | Auto API | API: test_hu33_pesajes::test_pesaje_120_dias_aparece_en_historial_y_en_columna_i | ✅ Pasó |
| **CP-08.2** | Dado un pesaje tipo "120 días" registrado cuando la cría tiene 105 días de edad | Cuando se guarda | El sistema muestra una advertencia "Edad fuera de rango (±10 días)" y permite confirmar **[PROPUESTO]** | Auto API | API: test_hu33_pesajes::test_edad_fuera_de_rango_avisa_pero_guarda | ✅ Pasó |
| **CP-08.3** | Dado un peso ≤ 0 o mayor a 200 kg | Cuando se guarda | Se rechaza | Auto API | API: test_hu33_pesajes::test_peso_fuera_de_rango_se_rechaza | ✅ Pasó |
| **CP-08.4** | Dada una madre en lactancia con 2 crías | Cuando se confirma el destete de ambas | La madre cambia a "Mantenimiento" y cada cría guarda su peso de destete, fecha y destino | Auto API | API: test_hu33_pesajes::test_madre_pasa_a_mantenimiento_al_destetar_a_todas_sus_crias | ✅ Pasó |

### RF-15 — Cálculos derivados: edad, GDP y circunferencia testicular

| Caso | Datos de prueba | Pasos | Resultado esperado | Tipo | Prueba | Resultado |
| --- | --- | --- | --- | --- | --- | --- |
| **CP-15.1** | Dado un animal nacido el 1 de agosto de 2026 | Cuando se consulta el 12 de noviembre de 2026 | La ficha muestra "3 meses 11 días" (103 días) | Auto API | API: test_hu47_sabana::test_edad_en_meses_y_dias_se_calcula_a_la_fecha_de_corte | ✅ Pasó |
| **CP-15.2** | Dada una cría con 3.2 kg al nacer y 17.0 kg al destete 60 días después | Cuando se consulta la ficha | La GDP nacimiento–destete es 0.230 kg/día | Auto API + Auto Android | API: test_hu36_gdp::test_ca_15_2_cria_de_3_2_kg_que_pesa_17_a_los_60_dias_gana_0_230; test_hu36_gdp::test_cria_de_3_2_kg_y_17_kg_al_destete_a_los_60_dias_gana_0_230<br>Android: androidTest/AnimalDetailScreenTest; test/RemoteAnimalWeightsTest | ✅ Pasó |
| **CP-15.3** | Dada una hembra | Cuando se abre su ficha | El campo de circunferencia testicular no se muestra | Auto Android | Android: androidTest/AnimalDetailScreenTest · femaleHasAgeLabelPinkHeaderAndNeverCircumference | ⏳ Correr en Android |

### RF-11 — Alerta de destete

| Caso | Datos de prueba | Pasos | Resultado esperado | Tipo | Prueba | Resultado |
| --- | --- | --- | --- | --- | --- | --- |
| **CP-11.1** | Dada una cría lactante que cumple 75 días hoy | Cuando corre la tarea diaria de alertas | El dispositivo muestra una notificación "Destete pendiente: folio X" aun sin internet | Auto Android | Android: test/AlertRulesTest | ⏳ Correr en Android |
| **CP-11.2** | Dado un rancho configurado a 60 días | Cuando una cría cumple 60 días | Se genera la alerta en ese momento | Auto Android | Android: test/AlertRulesTest; test/RemoteAlertDataSourceTest | ⏳ Correr en Android |
| **CP-11.3** | Dada una cría ya destetada o dada de baja | Cuando corre la tarea | No se genera la alerta | Auto Android | Android: test/AlertRulesTest; test/AlertRunnerTest | ⏳ Correr en Android |
| **CP-11.4** | Dada la notificación | Cuando el usuario la toca | Se abre la pantalla de confirmar destete de esa cría | Auto Android | Android: androidTest/NotificationSessionNavigationTest · savedRealNotificationRequiresLoginThenOpensItsLambAndBackStack; androidTest/WeaningNotificationIntentTest · notificationCarriesLambAndRanchForColdAndWarmActivity; test/WeaningNotificationTargetTest · notificationsNeverChooseAnotherRanch | ⏳ Correr en Android |

### RF-21 — Eventos reproductivos y alerta de parto próximo

| Caso | Datos de prueba | Pasos | Resultado esperado | Tipo | Prueba | Resultado |
| --- | --- | --- | --- | --- | --- | --- |
| **CP-21.1** | Dada una monta por IA el 1 de julio de 2026 | Cuando se registra | La ficha muestra "Parto probable: 26 nov – 30 nov 2026" (148–152 días) | Auto API + Auto Android | API: test_hu37_reproduccion::test_ia_calcula_ventana_148_a_152<br>Android: test/AlertRulesTest | ✅ Pasó |
| **CP-21.2** | Dado un empadre en grupo del 1 al 30 de julio | Cuando se registra | La ventana es del 26 de noviembre al 29 de diciembre | Auto API | API: test_hu37_reproduccion::test_monta_en_grupo_varias_hembras | ✅ Pasó |
| **CP-21.3** | Dada una ventana que inicia el 26 de noviembre | Cuando llega el 19 de noviembre | El dispositivo notifica "Mover a corral de parto: folio X" sin necesidad de internet | Auto Android | Android: test/AlertRulesTest; test/RemoteAlertDataSourceTest | ⏳ Correr en Android |
| **CP-21.4** | Dado que se registra el parto de esa hembra | Cuando se guarda | Las notificaciones pendientes de esa gestación se cancelan | Auto Android | Android: test/AlertRulesTest; test/AlertRunnerTest (+1) | ⏳ Correr en Android |
| **CP-21.5** | Dada una ventana que terminó sin parto registrado | Cuando corre la tarea diaria | Se notifica "Parto no registrado: revisar o avisar al veterinario" | Auto Android | Android: test/AlertRulesTest; test/RemoteAlertDataSourceTest | ⏳ Correr en Android |
| **CP-21.6** | Dada una hembra marcada como gestante | Cuando se confirma la preñez | Su estado reproductivo cambia a "Gestante" y cuenta como preñada en RF-10 | Auto API | API: test_hu37_reproduccion::test_prenez_confirmada_pasa_a_gestante | ✅ Pasó |

### RF-10 — Indicadores productivos esenciales (parcial)

| Caso | Datos de prueba | Pasos | Resultado esperado | Tipo | Prueba | Resultado |
| --- | --- | --- | --- | --- | --- | --- |
| **CP-10.1** | Dado un caso de prueba con 10 hembras expuestas, 9 preñadas, 8 paridas y 12 crías nacidas | Cuando se calculan los indicadores | Muestran 90.0 % de preñez, 88.9 % de partos y 1.50 de prolificidad | Auto API | API: test_hu50_indicadores::test_ca_10_1_diez_expuestas_nueve_prenadas_ocho_paridas_y_doce_crias; test_hu50_indicadores::test_caso_ca_10_1_de_punta_a_punta_y_cria_muerta_antes_del_destete | ✅ Pasó |
| **CP-10.2** | Dado el caso de prueba acordado con el Mtro. Meléndez | Cuando se comparan los resultados con su Excel | Coinciden con una tolerancia de ±0.1 (criterio de éxito 5) | Auto API + Manual | API: test_hu50_indicadores::test_ca_10_2_caso_oficial_hu46 (84.6 %, 90.9 %, 1.60, 18.8 %, 17.3 kg)<br>Manual: docs/hu46_caso_prueba_indicadores.md — falta la validación del Mtro. Meléndez (D-09) | ⏳ Pendiente |
| **CP-10.3** | Dado un periodo sin hembras expuestas | Cuando se calcula | El indicador muestra "Sin datos" y no un error ni una división entre cero | Auto API | API: test_hu50_indicadores::test_ca_10_3_periodo_sin_expuestas_es_sin_datos_y_no_divide_entre_cero; test_hu50_indicadores::test_un_periodo_sin_hembras_expuestas_da_sin_datos | ✅ Pasó |
| **CP-10.4** | Dado un rancho con 4 % de mortalidad | Cuando se ve el tablero | El valor aparece resaltado con icono y texto de alerta | Auto Android | Android: test/IndicatorsTest · fourPercentMortalityIsHighlightedAsAlert; test/IndicatorsTest · theAlertUsesTheUnroundedProportion | ⏳ Correr en Android |

### RF-13 — Exportación de la Sábana (.xlsx)

| Caso | Datos de prueba | Pasos | Resultado esperado | Tipo | Prueba | Resultado |
| --- | --- | --- | --- | --- | --- | --- |
| **CP-13.1** | Dado un rancho con 30 animales | Cuando se exporta la Sábana sin filtros | Se descarga un .xlsx que abre en Excel sin advertencias, con 24 columnas en el orden A–X y 30 filas de datos | Auto API | API: test_hu47_sabana::test_30_animales_dan_30_filas_de_datos; test_hu47_sabana::test_rancho_con_30_animales_exporta_30_filas | ✅ Pasó |
| **CP-13.2** | Dado un macho con circunferencia testicular de 32 cm | Cuando se exporta | La columna L muestra 32; para hembras, L queda vacía | Auto API | API: test_hu47_sabana::test_el_macho_trae_su_circunferencia_y_la_hembra_la_deja_vacia | ✅ Pasó |
| **CP-13.3** | Dado un animal sin pesaje de 150 días | Cuando se exporta | La columna J queda vacía (no 0) | Auto API | API: test_hu47_sabana::test_sin_pesaje_de_150_dias_la_celda_queda_vacia_no_en_cero | ✅ Pasó |
| **CP-13.4** | Dada una exportación generada el 12 nov 2026 a las 19:00 | Cuando se abre | La columna X muestra esa fecha y hora de corte, y las columnas F y G muestran la edad calculada a esa fecha | Auto API | API: test_hu47_sabana::test_x_es_la_fecha_y_hora_de_corte_como_valor_fijo; test_hu47_sabana::test_edad_en_meses_y_dias_se_calcula_a_la_fecha_de_corte | ✅ Pasó |
| **CP-13.5** | Dado un usuario Asociación con el rancho R2 activo | Cuando exporta | El archivo solo contiene animales de R2 y su nombre incluye el rancho y la fecha (`Sabana_<rancho>_<AAAA-MM-DD>.xlsx`) | Auto API | API: test_hu48_exportar_sabana::test_nombre_del_archivo_lleva_rancho_y_fecha; test_hu48_exportar_sabana::test_la_asociacion_con_r2_activo_solo_recibe_animales_de_r2 | ✅ Pasó |

### RF-14 — Captura offline con sincronización idempotente

| Caso | Datos de prueba | Pasos | Resultado esperado | Tipo | Prueba | Resultado |
| --- | --- | --- | --- | --- | --- | --- |
| **CP-14.1** | Dado un dispositivo sin conexión | Cuando el Encargado registra 3 pesajes | Se guardan localmente, se ven en las fichas y muestran el icono "Pendiente de sincronizar" | Auto Android | Android: test/RanchSnapshotTest; test/OfflineAnimalEditorTest | ⏳ Correr en Android |
| **CP-14.2** | Dadas operaciones pendientes | Cuando vuelve la conexión | Se envían automáticamente y el icono cambia a "Sincronizado" sin acción del usuario | Auto Android | Android: test/SyncProcessorTest · sendsContractFieldsInCaptureOrderAndMarksApplied | ⏳ Correr en Android |
| **CP-14.3** | Dada una operación con UUID ya procesado | Cuando se reenvía por un reintento | El servidor responde con éxito sin crear un registro duplicado | Auto API + Manual | API: test_hu41_sync::test_reenviar_el_mismo_lote_no_duplica<br>Manual: docs/hu41_sync_api.md | ✅ Pasó |
| **CP-14.4** | Dado un parto capturado offline con fecha de octubre que llega al servidor en noviembre | Cuando se sincroniza | El servidor lo rechaza por RN-03, la app lo marca como "Rechazado: requiere alta por la Asociación" y conserva la foto y los datos localmente **[A VALIDAR]** D-04 | Auto API + Auto Android + Manual | API: test_hu41_sync::test_parto_de_mes_cerrado_fuera_de_gracia_se_rechaza_con_ov002<br>Android: test/RanchSnapshotTest · rejectedCreateKeepsItsDataAndRejectedEditDoesNot<br>Manual: docs/hu41_sync_api.md | ✅ Pasó |
| **CP-14.5** | Dado un conflicto entre dos ediciones del mismo dato no bloqueado | Cuando se sincronizan | Prevalece la última modificación recibida por el servidor y queda registro de la versión descartada **[A VALIDAR]** D-05 | Auto API + Manual | API: test_hu41_sync::test_edicion_con_version_vieja_es_conflicto<br>Manual: D-05 sigue **[A VALIDAR]** en el SRS. Lo implementado es control optimista: el servidor marca conflicto y conserva su versión (supuesto de docs/hu41_sync_api.md), no "gana la última" | ⏳ Pendiente |

### RNF-01 — Rendimiento en Android de gama media/baja

| Caso | Datos de prueba | Pasos | Resultado esperado | Tipo | Prueba | Resultado |
| --- | --- | --- | --- | --- | --- | --- |
| **CP-N01.1** | Dado un dispositivo o emulador de gama baja (2 GB RAM) | Cuando se abre la app en arranque en frío | El inventario es usable en ≤ 3 s | Manual | Manual: Medir arranque en frío en emulador de 2 GB RAM (cronómetro) | ❌ Sin prueba |
| **CP-N01.2** | Dado un inventario local de 1,000 animales | Cuando se desplaza la lista | No hay congelamientos visibles y la búsqueda responde en ≤ 1 s | Auto Android | Android: androidTest/InventoryScreenTest · thousandAnimalsCanScrollAndSearchInUnderOneSecond | ⏳ Correr en Android |
| **CP-N01.3** | Dada una foto de parto | Cuando se adjunta | Se comprime a ≤ 500 KB antes de guardarla y subirla | Auto Android | Android: test/PhotoCompressionTest; test/BirthFormTest | ⏳ Correr en Android |

### RNF-02 — Seguridad y aislamiento

| Caso | Datos de prueba | Pasos | Resultado esperado | Tipo | Prueba | Resultado |
| --- | --- | --- | --- | --- | --- | --- |
| **CP-N02.1** | Dada la batería de pruebas de autorización | Cuando se ejecuta contra todos los endpoints con un usuario de otro rancho | El 100 % responde 403/404 (criterio de éxito 3) | Auto API + Manual | API: test_hu15_autorizacion::test_ataque<br>Manual: docs/hu15_autorizacion.md | ✅ Pasó |
| **CP-N02.2** | Dada una petición HTTP sin TLS | Cuando llega al backend | Se redirige a HTTPS o se rechaza | Manual | Manual: Revisión 3-dic: `curl -I http://arete-api-90hx.onrender.com/salud` responde `301 Moved Permanently` con `Location: https://arete-api-90hx.onrender.com/salud` | ✅ Validado |
| **CP-N02.3** | Dada la URL de una foto de evidencia | Cuando se accede sin token válido o desde otro rancho | Se deniega el acceso | Auto API | API: test_hu05_fotos::test_foto_de_otro_rancho_da_404 | ✅ Pasó |
| **CP-N02.4** | Dado el repositorio | Cuando se revisa | No contiene secretos (cadenas de conexión, llaves JWT); se cargan desde variables de entorno | Manual | Manual: Revisión 2-dic: `git grep` sin secretos reales; `.env` en .gitignore (solo una llave falsa de prueba) | ✅ Validado |

### RNF-03 — Mantenibilidad y escalabilidad

| Caso | Datos de prueba | Pasos | Resultado esperado | Tipo | Prueba | Resultado |
| --- | --- | --- | --- | --- | --- | --- |
| **CP-N03.1** | Dado el backend desplegado | Cuando se abre `/docs` | Se muestra la especificación OpenAPI de todos los endpoints | Auto API | API: test_salud::test_docs_disponible | ✅ Pasó |
| **CP-N03.2** | Dado un PR | Cuando se intenta fusionar a `main` sin una aprobación | GitHub lo bloquea | Manual | Manual: Revisión 2-dic: el PR #44 pidió "at least 1 approving review" y el check obligatorio "pytest (api)" | ✅ Validado |
| **CP-N03.3** | Dadas las reglas RN-03 a RN-06 y RN-09 | Cuando se ejecutan las pruebas automatizadas del backend | Cada regla tiene al menos una prueba que pasa | Auto API | API: test_hu55_reglas_negocio (matriz RN-03 a RN-09) | ✅ Pasó |
| **CP-N03.4** | Dada la lectura de aretes | Cuando se revisa el código Android | Está detrás de la interfaz `LectorArete` con implementaciones simulada, NFC y QR intercambiables | Auto Android | Android: test/SimulatedLectorAreteTest; test/TagReaderTest | ⏳ Correr en Android |

### RNF-04 — Usabilidad en campo

| Caso | Datos de prueba | Pasos | Resultado esperado | Tipo | Prueba | Resultado |
| --- | --- | --- | --- | --- | --- | --- |
| **CP-N04.1** | Dada cualquier pantalla de captura | Cuando se mide | Los botones principales tienen al menos 56 dp de alto y el texto base es de al menos 16 sp | Auto Android + Manual | Android: androidTest/AnimalEditorScreenTest · approximateDateRowIsTallAndTheTextAlsoTogglesIt<br>Manual: auditoría de código en docs/hu56_auditoria_ux.md; falta medir con Layout Inspector | ⏳ Pendiente |
| **CP-N04.2** | Dada la pantalla principal | Cuando un usuario registra un pesaje de un animal ya identificado | Lo completa en ≤ 3 toques más la captura del número | Manual | Manual: HU-34 ya está en main; falta contar los toques al registrar un pesaje desde la ficha | ❌ Sin prueba |
| **CP-N04.3** | Dado el código de color rosa/azul | Cuando se usa | Siempre va acompañado de texto o icono (accesible para daltonismo) | Auto Android | Android: androidTest/BirthWizardScreenTest; androidTest/AnimalDetailScreenTest | ⏳ Correr en Android |
| **CP-N04.4** | Dada una prueba con al menos un stakeholder de dominio | Cuando registra un parto completo sin ayuda | Lo califica como "usable en campo" (criterio de éxito 6) | Manual | Manual: Prueba de usabilidad con un stakeholder (registrar un parto sin ayuda) | ❌ Sin prueba |

### RNF-05 — Despliegue en la nube a costo cero

| Caso | Datos de prueba | Pasos | Resultado esperado | Tipo | Prueba | Resultado |
| --- | --- | --- | --- | --- | --- | --- |
| **CP-N05.1** | Dado el entorno de producción | Cuando se ejecuta la demo end-to-end (parto con foto → panel de la Asociación → Sábana) | Todo ocurre contra servicios en la nube, no en localhost (criterio de éxito 1) | Auto API + Manual | API: test_hu58_ensayo::test_flujo_completo_parto_panel_y_sabana<br>Manual: docs/hu58_demo_y_cierre.md — ensayo en vivo pendiente | ⏳ Pendiente |
| **CP-N05.2** | Dadas las cuentas de nube del proyecto | Cuando se revisa la facturación al cierre | El costo es $0 (criterio de éxito 7) | Manual | Manual: docs/hu58_demo_y_cierre.md §4 — capturas de facturación pendientes | ⏳ Pendiente |
| **CP-N05.3** | Dado un servicio con "arranque en frío" (p. ej., plan gratuito que se suspende) | Cuando se hace la primera petición tras inactividad | La app muestra un indicador de carga y reintenta, sin perder la captura | Auto API + Manual | API: test_hu58_ensayo::test_espera_a_que_render_despierte<br>Manual: docs/hu58_demo_y_cierre.md | ✅ Pasó |

### RNF-06 — Integridad y trazabilidad de datos

| Caso | Datos de prueba | Pasos | Resultado esperado | Tipo | Prueba | Resultado |
| --- | --- | --- | --- | --- | --- | --- |
| **CP-N06.1** | Dado cualquier animal, parto o pesaje | Cuando se crea | Tiene un UUID y marcas de creación (usuario y fecha UTC) | Auto API + Auto Android | API: test_hu21_bajas::test_el_id_lo_puede_mandar_la_app_para_trabajar_offline<br>Android: test/AnimalFormTest · createPersistsUuidAndEditKeepsIdentity… | ✅ Pasó |
| **CP-N06.2** | Dado un parto registrado a las 23:30 del último día del mes (hora de Jalisco) | Cuando el servidor evalúa RN-03 | Usa la zona America/Mexico_City y no UTC | Auto API | API: test_hu55_reglas_negocio::test_23_30_del_ultimo_dia_del_mes_sigue_siendo_ese_mes; test_hu55_reglas_negocio::test_el_trigger_usa_la_zona_del_rancho_y_no_utc; test_hu55_reglas_negocio::test_sin_parametros_el_trigger_usa_hora_de_jalisco | ✅ Pasó |
| **CP-N06.3** | Dada la víspera de la demo | Cuando se revisa | Existe un respaldo descargado de la BD | Manual | Manual: docs/hu58_demo_y_cierre.md §2 — respaldo de la víspera pendiente | ⏳ Pendiente |

## 8. Huecos y riesgos

| Caso | Hueco | Acción | Dueño |
| --- | --- | --- | --- |
| CP-10.2 | HU-50 ya reproduce el caso de HU-46 (`test_ca_10_2_caso_oficial_hu46`); falta que el Mtro. Meléndez valide las fórmulas (D-09) | Llevar el caso de HU-46 al asesor y registrar D-09 | Max / equipo de HU-46 |
| CP-14.5 | D-05 sigue [A VALIDAR] en el SRS; lo implementado (conflicto con control optimista) no es lo que dice CA-14.5 | Decidir D-05 y actualizar CA-14.5 en el SRS | Equipo / docentes |
| CP-N01.1, CP-N04.1, CP-N04.2, CP-N04.4 | Medidas de rendimiento y usabilidad solo se pueden hacer a mano (HU-56 dejó la auditoría de código; falta medir) | Ejecutar en HU-61 con emulador API 26 / 2 GB y un stakeholder | Max (QA) |
| CP-N05.1, CP-N05.2, CP-N06.3 | Ensayo de la demo, facturación $0 y respaldo de la víspera | Seguir `docs/hu58_demo_y_cierre.md` | Equipo HU-58 |
| Todas las ⏳ Android | No hay CI de Android | Correr `testDebugUnitTest` y `connectedDebugAndroidTest` y guardar el log en HU-61 | Max (QA) |

## 9. Registro de defectos

Los defectos se reportan como tarjeta en Trello (etiqueta *Bug*) con: caso (CP-xx), pasos para reproducir, resultado esperado vs. obtenido, captura y severidad (alta / media / baja). La corrección enlaza la tarjeta en su PR y se vuelve a correr el caso.

## 10. Mantenimiento

Al terminar una HU, su autor actualiza la fila de su requisito en §6 y la columna *Resultado* de sus casos en §7. Las pruebas nuevas deben llevar el CA en un comentario (`# CA-xx.y` en Python, `// CA-xx.y` en Kotlin) para que la matriz se pueda revisar con `grep`.
