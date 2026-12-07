// Datos de los carretes (los mismos que en la app)
const CARRETES = [
  { id: "oro200", nombre: "ORO", iso: 200, tipo: "Color negativo", color: "#D9A21E", nota: "Cálido y amable. Tardes de verano, cielos amarillentos." },
  { id: "retrato400", nombre: "RETRATO", iso: 400, tipo: "Color negativo", color: "#E8DCC2", nota: "Pieles suaves, contraste bajo, pasteles." },
  { id: "cine800t", nombre: "CINE", iso: 800, tipo: "Tungsteno 800T", color: "#2B3036", nota: "Película de cine para luz artificial. Halos rojos alrededor de las luces." },
  { id: "diapo100", nombre: "DIAPOSITIVA", iso: 100, tipo: "Diapositiva E-6", color: "#2853A0", nota: "Colores profundos, negros densos, poco margen. Para días de sol." },
  { id: "verde400", nombre: "VERDE", iso: 400, tipo: "Color negativo", color: "#2F7A4A", nota: "Verdes fríos y sombras azuladas. Ciudad y follaje." },
  { id: "cruzado200", nombre: "CRUZADO", iso: 200, tipo: "Proceso cruzado", color: "#6E3A73", nota: "Diapositiva revelada como negativo: amarillos, cian y contraste brutal." },
  { id: "caducado400", nombre: "CADUCADO", iso: 400, tipo: "Vencido 2004", color: "#7A5836", nota: "Un carrete olvidado en un cajón. Colores corridos y fugas de luz." },
  { id: "instant", nombre: "INSTANTÁNEA", iso: 640, tipo: "Instantánea", color: "#F1EDE4", nota: "Marco blanco, negros azulados, luces cremosas." },
  { id: "sol160", nombre: "SOL", iso: 160, tipo: "Color negativo", color: "#E37B2C", nota: "Natural y fino. Tonos de piel honestos, verdes suaves." },
  { id: "dia50d", nombre: "ÁMBAR", iso: 50, tipo: "Cine diurno 50D", color: "#B8862E", nota: "Película de cine para luz de día. Grano finísimo, colores limpios y profundos." },
  { id: "noche500t", nombre: "NOCHE", iso: 500, tipo: "Cine tungsteno 500T", color: "#1F3A44", nota: "Para la noche de la ciudad: neones, faroles y sombras verdosas." },
  { id: "lomo100", nombre: "LOMO", iso: 100, tipo: "Juguete plástico", color: "#C8362B", nota: "Cámara de plástico: colores reventados, viñeta oscura y fugas de luz." },
  { id: "plata400", nombre: "PLATA", iso: 400, tipo: "Blanco y negro", color: "#DCDCD6", nota: "Blanco y negro clásico de reportaje. Grano visible, grises ricos." },
  { id: "gris100", nombre: "GRIS", iso: 100, tipo: "B/N grano fino", color: "#9A9C98", nota: "Blanco y negro finísimo y limpio. Muchos grises, nada de drama." },
  { id: "orto25", nombre: "ORTO", iso: 25, tipo: "B/N ortocromático", color: "#5B4A3A", nota: "Ciega al rojo: labios y pecas oscuras, cielos blancos. Como los retratos de hace un siglo." },
  { id: "funcion250", nombre: "FUNCIÓN", iso: 250, tipo: "Cine B/N", color: "#2E2A26", nota: "Negativo de cine en blanco y negro: cine negro de los 50, luces que brillan." },
  { id: "calle1600", nombre: "CALLE", iso: 1600, tipo: "B/N empujado", color: "#C9B03A", nota: "Reportaje de noche empujado dos pasos. Grano de arena y contraste duro." },
  { id: "niebla400", nombre: "NIEBLA", iso: 400, tipo: "B/N suave", color: "#B7B2A8", nota: "Grises lechosos, negros que nunca llegan a negro. Melancolía de domingo." },
  { id: "noir3200", nombre: "NOIR", iso: 3200, tipo: "B/N forzado", color: "#141414", nota: "Forzado a 3200. Negros que se comen todo, grano grueso." },
  { id: "sepia100", nombre: "SEPIA", iso: 100, tipo: "B/N virado", color: "#8A5A33", nota: "Blanco y negro virado al sepia, como las fotos del álbum de los abuelos." },
  { id: "infrarrojo", nombre: "INFRARROJO", iso: 400, tipo: "B/N infrarrojo", color: "#3A1D1D", nota: "Hojas blancas como nieve, cielos negros. Un mundo que el ojo no ve." },
  { id: "ciano", nombre: "CIANOTIPO", iso: 25, tipo: "Impresión al sol", color: "#1F4E8C", nota: "Copia azul de hierro, como los planos antiguos." },
];

// --- Enlaces: en GitHub Pages (usuario.github.io/repo) se arma solo el enlace al código
(function enlaces() {
  const host = location.hostname;
  if (host.endsWith(".github.io")) {
    const usuario = host.replace(".github.io", "");
    const repo = location.pathname.split("/").filter(Boolean)[0] || `${usuario}.github.io`;
    document.getElementById("repo").href = `https://github.com/${usuario}/${repo}`;
  }
})();

// --- Tira de negativo (se duplica para que el avance sea continuo)
(function tira() {
  const pista = document.getElementById("pista");
  const orden = CARRETES.map((c) => c.id);
  const html = (n0) => orden.map((id, i) => {
    const c = CARRETES.find((x) => x.id === id);
    const n = n0 + i;
    return `<div class="cuadro"><small>ROLLO36 ${c.nombre} ${c.iso}&nbsp;&nbsp;▸${n}</small><img src="img/${id}.jpg" alt="Muestra ${c.nombre} ${c.iso}" loading="lazy" width="600" height="400"><small class="abajo">${n}A&nbsp;&nbsp;&nbsp;▸&nbsp;&nbsp;&nbsp;${n + 1}</small></div>`;
  }).join("");
  pista.innerHTML = html(1) + html(1);
})();

// --- Comparador antes / después
(function comparador() {
  const fig = document.getElementById("comparador");
  const antes = document.getElementById("antes");
  const linea = document.getElementById("linea");
  const rango = document.getElementById("rango");
  const ajustar = () => {
    const v = rango.value / 100;
    const ancho = fig.clientWidth - 28;
    antes.style.width = `${ancho * v}px`;
    antes.style.setProperty("--ancho", `${ancho}px`);
    linea.style.left = `${14 + ancho * v}px`;
  };
  rango.addEventListener("input", ajustar);
  addEventListener("resize", ajustar);
  ajustar();
})();

// --- Hoja de contactos + ficha técnica
(function contactos() {
  const cont = document.getElementById("contactos");
  const ficha = document.getElementById("ficha");
  const lapiz = document.getElementById("lapiz");
  const sala = document.getElementById("carretes");

  CARRETES.forEach((c, i) => {
    const b = document.createElement("button");
    b.className = "contacto";
    b.type = "button";
    if (c.id === "noche500t") b.classList.add("marcado");
    b.innerHTML = `<span class="borde arriba">▸${i * 2 + 1}&nbsp;&nbsp;${c.nombre} ${c.iso}</span>
      <img src="img/${c.id}.jpg" alt="${c.nombre} ${c.iso}" loading="lazy" width="600" height="400">
      <span class="borde abajo">${i * 2 + 1}A&nbsp;&nbsp;&nbsp;${c.tipo.toUpperCase()}</span>`;
    b.addEventListener("click", () => elegir(c, b));
    cont.appendChild(b);
  });

  function elegir(c, el) {
    ficha.innerHTML = `<b>${c.nombre} ${c.iso}</b> · ${c.tipo}. ${c.nota}`;
    const r = el.getBoundingClientRect();
    const s = sala.getBoundingClientRect();
    lapiz.style.left = `${r.left - s.left - r.width * 0.12}px`;
    lapiz.style.top = `${r.top - s.top - r.height * 0.1}px`;
    lapiz.style.width = `${r.width * 1.24}px`;
    lapiz.classList.remove("visible");
    void lapiz.offsetWidth;
    lapiz.classList.add("visible");
  }

  const tabla = document.getElementById("tabla");
  tabla.innerHTML = CARRETES.map((c) =>
    `<tr><td><span class="lata" style="background:${c.color}"></span>${c.nombre}</td><td>${c.iso}</td><td>${c.tipo}</td><td>${c.nota}</td></tr>`
  ).join("");
})();
