"use strict";

// HU-16 · CA-03.2: filtra el selector de rancho de la cabecera mientras se escribe.
const buscar = document.querySelector("#buscar-rancho");
const selector = document.querySelector("#selector-rancho");

if (buscar && selector) {
  const opciones = Array.from(selector.options).map((o) => ({
    value: o.value,
    text: o.textContent.trim(),
  }));

  // Ignora acentos y mayúsculas: "jose" encuentra "José".
  const normalizar = (s) =>
    s.normalize("NFD").replace(/\p{Diacritic}/gu, "").toLocaleLowerCase("es");

  buscar.addEventListener("input", () => {
    const anterior = selector.value;
    const texto = normalizar(buscar.value.trim());
    const filtradas = opciones.filter((o) => normalizar(o.text).includes(texto));

    selector.replaceChildren(...filtradas.map((o) => new Option(o.text, o.value)));
    selector.value = filtradas.some((o) => o.value === anterior)
      ? anterior
      : (filtradas[0]?.value || "");

    document.querySelector("#sin-resultados").hidden = filtradas.length > 0;
    document.querySelector("#elegir-rancho").disabled = filtradas.length === 0;
  });
}

// Casillas "Mostrar contraseña".
document.querySelectorAll("[data-password]").forEach((casilla) => {
  casilla.addEventListener("change", () => {
    document.getElementById(casilla.dataset.password).type = casilla.checked ? "text" : "password";
  });
});
