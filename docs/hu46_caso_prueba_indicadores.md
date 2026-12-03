# HU-46 — Caso de prueba oficial de indicadores

Actualizado el 02/12/2026. [PR #44](https://github.com/eCastilloe/arete-app-ovinos/pull/44) · [Trello](https://trello.com/c/mteTBN1c/48-hu-46-caso-de-prueba-oficial-de-indicadores-3).

Copia legible del libro [HU-46_caso_prueba_indicadores.xlsx](HU-46_caso_prueba_indicadores.xlsx). Si se cambia uno, hay que cambiar el otro.

## Estado

- **Fórmulas:** las de SRS RF-10 y contexto §8. **Pendiente de validar con el Mtro. Meléndez** (criterio 2 de HU-46).
- **Pregunta abierta para el asesor:** ¿el % de partos se calcula sobre hembras **preñadas** (hoja "Parámetros" y SRS: paridas / preñadas) o sobre **expuestas** (hoja "Registro": paridas / expuestas)? Este caso usa **preñadas**, como el SRS (CA-10.1) y HU-50. Si el asesor dice que es sobre expuestas, hay que cambiar a la vez este caso, el SRS (RF-10, CA-10.1) y HU-50.
- **Decisión D-09 (borrador):** las cinco fórmulas de la tabla de abajo. Falta registrarla en el tablero (criterio 3).

## Dataset: hembras

13 hembras expuestas al empadre. Las columnas de crías salen de la tabla de crías.

| Arete | Expuesta | Preñada | Parió | Nacidas | Destetadas | Muertas antes del destete | En lactancia | Peso destetados (kg) | Nota |
| --- | --- | --- | --- | ---: | ---: | ---: | ---: | ---: | --- |
| H01 | Sí | Sí | Sí | 2 | 2 | 0 | 0 | 35 | Gemelos |
| H02 | Sí | Sí | Sí | 1 | 1 | 0 | 0 | 20 | |
| H03 | Sí | No | No | 0 | 0 | 0 | 0 | 0 | Vacía |
| H04 | Sí | Sí | Sí | 2 | 1 | 1 | 0 | 16 | Gemelos; murió 1 cría antes del destete |
| H05 | Sí | Sí | Sí | 1 | 1 | 0 | 0 | 19 | |
| H06 | Sí | Sí | No | 0 | 0 | 0 | 0 | 0 | Abortó (preñada pero no parió) |
| H07 | Sí | No | No | 0 | 0 | 0 | 0 | 0 | Vacía |
| H08 | Sí | Sí | Sí | 3 | 2 | 1 | 0 | 29 | Trillizos; murió 1 antes del destete |
| H09 | Sí | Sí | Sí | 1 | 1 | 0 | 0 | 21 | |
| H10 | Sí | Sí | Sí | 2 | 2 | 0 | 0 | 35 | Gemelos |
| H11 | Sí | Sí | Sí | 1 | 0 | 1 | 0 | 0 | Su única cría murió antes del destete |
| H12 | Sí | Sí | Sí | 2 | 2 | 0 | 0 | 33 | Gemelos |
| H13 | Sí | Sí | Sí | 1 | 0 | 0 | 1 | 0 | Parió hace poco: su cría sigue en lactancia |

## Dataset: crías

Una fila por cría, como las guarda la app.

| Cría | Madre | Estado | Peso al destete (kg) |
| --- | --- | --- | ---: |
| H01-1 | H01 | Destetada | 18 |
| H01-2 | H01 | Destetada | 17 |
| H02-1 | H02 | Destetada | 20 |
| H04-1 | H04 | Destetada | 16 |
| H04-2 | H04 | Murió antes del destete | |
| H05-1 | H05 | Destetada | 19 |
| H08-1 | H08 | Destetada | 15 |
| H08-2 | H08 | Destetada | 14 |
| H08-3 | H08 | Murió antes del destete | |
| H09-1 | H09 | Destetada | 21 |
| H10-1 | H10 | Destetada | 17 |
| H10-2 | H10 | Destetada | 18 |
| H11-1 | H11 | Murió antes del destete | |
| H12-1 | H12 | Destetada | 16 |
| H12-2 | H12 | Destetada | 17 |
| H13-1 | H13 | En lactancia | |

## Totales

| Concepto | Valor |
| --- | ---: |
| Hembras expuestas | 13 |
| Hembras preñadas (incluye la que abortó) | 11 |
| Hembras paridas | 10 |
| Crías nacidas | 16 |
| Crías destetadas | 12 |
| Crías muertas antes del destete | 3 |
| Crías en lactancia | 1 |
| Peso total de destetados | 208 kg |

## Resultados esperados

| Indicador | Fórmula (SRS RF-10) | Cálculo | Esperado | Cómo lo muestra la app (HU-50) |
| --- | --- | --- | ---: | ---: |
| % de preñez | Preñadas / Expuestas | 11 / 13 | 84.62 % | 84.6 % |
| % de partos | Paridas / Preñadas | 10 / 11 | 90.91 % | 90.9 % |
| Prolificidad | Crías nacidas / Paridas | 16 / 10 | 1.60 | 1.60 |
| Mortalidad nacimiento–destete | Crías muertas antes del destete / Crías nacidas | 3 / 16 | 18.75 % | 18.8 % |
| Peso promedio al destete | Peso total destetados / Crías destetadas | 208 / 12 | 17.33 kg | 17.3 kg |

La última columna usa el redondeo de HU-50 (% con 1 decimal, prolificidad con 2 y peso con 1, "half up"). Se comprobó pasando estos conteos a `calcular_indicadores` del PR #59. CA-10.2 pide coincidir con ±0.1.

## Fórmulas que el caso descarta a propósito

| Fórmula | Daría | Por qué no se usa |
| --- | ---: | --- |
| % de partos = Paridas / Expuestas | 76.92 % | Es la de la hoja "Registro"; el SRS usa preñadas. Pendiente con el asesor. |
| Mortalidad = 1 − Destetadas / Nacidas | 25.00 % | Cuenta como muerta a la cría que sigue lactando (H13-1). |

"% de destete" (destetadas / expuestas) no está en RF-10 ni en los criterios de HU-46, así que no se incluye.
