package com.rollo36.camara

import android.graphics.Color
import android.graphics.ColorMatrix

enum class Border { NEGATIVE, INSTANT }

/**
 * Un "carrete". Todos los valores están pensados en 0..1 salvo que se indique.
 * Los nombres son propios: cada uno está inspirado en una familia de película, no en una marca.
 */
data class FilmStock(
    val id: String,
    val name: String,
    val iso: Int,
    val kind: String,
    val note: String,
    val canister: Int,
    val label: Int,
    val bw: Boolean = false,
    val bwMix: FloatArray = floatArrayOf(0.30f, 0.59f, 0.11f),
    val saturation: Float = 1f,
    val contrast: Float = 0.2f,      // -0.5 (plano) .. 1 (duro)
    val fade: Float = 0.03f,         // levanta negros
    val whitePoint: Float = 1f,      // comprime altas luces
    val temp: Float = 0f,            // -1 frío .. 1 cálido
    val tint: Float = 0f,            // -1 verde .. 1 magenta
    val gamma: FloatArray = floatArrayOf(1f, 1f, 1f),
    val shadowTint: FloatArray = floatArrayOf(0.5f, 0.5f, 0.5f),
    val shadowAmt: Float = 0f,
    val highTint: FloatArray = floatArrayOf(0.5f, 0.5f, 0.5f),
    val highAmt: Float = 0f,
    val grain: Float = 0.3f,
    val grainSize: Float = 1f,
    val halation: Float = 0.1f,
    val bloom: Float = 0.05f,
    val vignette: Float = 0.3f,
    val leakChance: Float = 0.15f,
    val border: Border = Border.NEGATIVE,
    val lens: Float = 1f,            // suavidad + desenfoque de fondo del objetivo (0 = nítido)
    val damage: Float = 0f,          // rayas y polvo en el modo cine (0 = película limpia)
) {
    /** Aproximación rápida para el visor en vivo (la foto final usa el revelado completo). */
    fun previewMatrix(): ColorMatrix {
        val cm = ColorMatrix()
        if (bw) {
            val (r, g, b) = Triple(bwMix[0], bwMix[1], bwMix[2])
            cm.set(floatArrayOf(r, g, b, 0f, 0f, r, g, b, 0f, 0f, r, g, b, 0f, 0f, 0f, 0f, 0f, 1f, 0f))
        } else {
            cm.setSaturation(saturation)
            val wb = ColorMatrix()
            wb.setScale(
                1f + temp * 0.12f + tint * 0.04f + (1f - gamma[0]) * 0.4f,
                1f - tint * 0.08f + (1f - gamma[1]) * 0.4f,
                1f - temp * 0.12f + tint * 0.04f + (1f - gamma[2]) * 0.4f,
                1f
            )
            cm.postConcat(wb)
        }
        val k = 1f + contrast * 0.55f
        val off = 128f * (1f - k)
        cm.postConcat(ColorMatrix(floatArrayOf(k, 0f, 0f, 0f, off, 0f, k, 0f, 0f, off, 0f, 0f, k, 0f, off, 0f, 0f, 0f, 1f, 0f)))
        val range = (whitePoint - fade)
        fun sh(i: Int) = fade * 255f + (shadowTint[i] - 0.5f) * shadowAmt * 70f
        fun hi(i: Int) = range * (1f + (highTint[i] - 0.5f) * highAmt * 0.5f)
        cm.postConcat(
            ColorMatrix(
                floatArrayOf(
                    hi(0), 0f, 0f, 0f, sh(0),
                    0f, hi(1), 0f, 0f, sh(1),
                    0f, 0f, hi(2), 0f, sh(2),
                    0f, 0f, 0f, 1f, 0f
                )
            )
        )
        return cm
    }

    companion object {
        private fun c(hex: String) = Color.parseColor(hex)
        private fun t(r: Float, g: Float, b: Float) = floatArrayOf(r, g, b)

        val ALL = listOf(
            FilmStock(
                "oro200", "ORO", 200, "COLOR NEGATIVO",
                "Cálido y amable. Tardes de verano, cielos amarillentos.",
                c("#D9A21E"), c("#B3261E"),
                saturation = 1.12f, contrast = 0.25f, fade = 0.035f, temp = 0.35f, tint = 0.04f,
                gamma = t(0.96f, 1f, 1.07f),
                shadowTint = t(0.45f, 0.45f, 0.56f), shadowAmt = 0.25f,
                highTint = t(0.64f, 0.55f, 0.40f), highAmt = 0.3f,
                grain = 0.35f, halation = 0.18f, vignette = 0.32f
            ),
            FilmStock(
                "retrato400", "RETRATO", 400, "COLOR NEGATIVO",
                "Pieles suaves, contraste bajo, pasteles.",
                c("#E8DCC2"), c("#7A4A2A"),
                saturation = 0.86f, contrast = 0.05f, fade = 0.06f, whitePoint = 0.96f, temp = 0.14f, tint = 0.05f,
                gamma = t(0.98f, 0.99f, 1.02f),
                shadowTint = t(0.47f, 0.50f, 0.54f), shadowAmt = 0.25f,
                highTint = t(0.60f, 0.53f, 0.47f), highAmt = 0.22f,
                grain = 0.3f, halation = 0.12f, bloom = 0.08f, vignette = 0.2f
            ),
            FilmStock(
                "cine800t", "CINE", 800, "TUNGSTENO 800T",
                "Película de cine balanceada para luz artificial. Halos rojos en las luces.",
                c("#2B3036"), c("#F28A2E"),
                saturation = 1.0f, contrast = 0.3f, fade = 0.045f, temp = -0.45f, tint = -0.04f,
                gamma = t(1.0f, 0.98f, 0.96f),
                shadowTint = t(0.34f, 0.55f, 0.60f), shadowAmt = 0.4f,
                highTint = t(0.66f, 0.50f, 0.40f), highAmt = 0.22f,
                grain = 0.5f, grainSize = 1.3f, halation = 0.85f, bloom = 0.22f, vignette = 0.35f
            ),
            FilmStock(
                "diapo100", "DIAPOSITIVA", 100, "DIAPOSITIVA E-6",
                "Colores profundos, negros densos, poco margen. Para días de sol.",
                c("#2853A0"), c("#F4EFE6"),
                saturation = 1.35f, contrast = 0.62f, fade = 0f, temp = 0.04f,
                gamma = t(1f, 1f, 0.95f),
                shadowTint = t(0.44f, 0.44f, 0.62f), shadowAmt = 0.25f,
                grain = 0.15f, halation = 0.05f, vignette = 0.42f, leakChance = 0.08f, lens = 0.85f
            ),
            FilmStock(
                "verde400", "VERDE", 400, "COLOR NEGATIVO",
                "Verdes fríos y sombras azuladas. Ciudad y follaje.",
                c("#2F7A4A"), c("#F4EFE6"),
                saturation = 1.04f, contrast = 0.3f, fade = 0.045f, temp = -0.1f, tint = -0.25f,
                gamma = t(1.03f, 0.98f, 0.98f),
                shadowTint = t(0.40f, 0.56f, 0.52f), shadowAmt = 0.32f,
                highTint = t(0.56f, 0.56f, 0.47f), highAmt = 0.2f,
                grain = 0.38f, halation = 0.12f, vignette = 0.3f
            ),
            FilmStock(
                "cruzado200", "CRUZADO", 200, "PROCESO CRUZADO",
                "Diapositiva revelada como negativo: amarillos, cian y contraste brutal.",
                c("#6E3A73"), c("#F2D33A"),
                saturation = 1.3f, contrast = 0.72f, fade = 0.02f, temp = 0.1f, tint = -0.2f,
                gamma = t(0.9f, 0.86f, 1.35f),
                shadowTint = t(0.34f, 0.40f, 0.66f), shadowAmt = 0.42f,
                highTint = t(0.66f, 0.66f, 0.34f), highAmt = 0.38f,
                grain = 0.32f, halation = 0.15f, vignette = 0.45f, leakChance = 0.25f
            ),
            FilmStock(
                "caducado400", "CADUCADO", 400, "VENCIDO 2004",
                "Un carrete olvidado en un cajón. Colores corridos y fugas de luz.",
                c("#7A5836"), c("#E9D9B8"),
                saturation = 0.8f, contrast = 0.08f, fade = 0.12f, whitePoint = 0.9f, temp = 0.22f, tint = 0.25f,
                gamma = t(0.95f, 1.04f, 1.02f),
                shadowTint = t(0.55f, 0.42f, 0.58f), shadowAmt = 0.35f,
                highTint = t(0.62f, 0.58f, 0.42f), highAmt = 0.3f,
                grain = 0.62f, grainSize = 1.5f, halation = 0.2f, bloom = 0.1f, vignette = 0.5f, leakChance = 0.8f, lens = 1.1f, damage = 1f
            ),
            FilmStock(
                "instant", "INSTANTÁNEA", 640, "INSTANTÁNEA",
                "Marco blanco, negros azulados, luces cremosas.",
                c("#F1EDE4"), c("#262626"),
                saturation = 0.84f, contrast = 0.14f, fade = 0.1f, whitePoint = 0.92f, temp = 0.25f, tint = 0.05f,
                shadowTint = t(0.44f, 0.50f, 0.62f), shadowAmt = 0.32f,
                highTint = t(0.62f, 0.58f, 0.45f), highAmt = 0.3f,
                grain = 0.2f, halation = 0.1f, bloom = 0.12f, vignette = 0.45f, leakChance = 0.2f,
                border = Border.INSTANT, lens = 1.2f
            ),
            FilmStock(
                "sol160", "SOL", 160, "COLOR NEGATIVO",
                "Natural y fino. Tonos de piel honestos, verdes suaves.",
                c("#E37B2C"), c("#FFF4E0"),
                saturation = 0.95f, contrast = 0.15f, fade = 0.04f, whitePoint = 0.97f, temp = 0.08f, tint = 0.02f,
                shadowTint = t(0.47f, 0.49f, 0.53f), shadowAmt = 0.2f,
                highTint = t(0.57f, 0.53f, 0.48f), highAmt = 0.18f,
                grain = 0.22f, halation = 0.08f, vignette = 0.22f
            ),
            FilmStock(
                "dia50d", "ÁMBAR", 50, "CINE DIURNO 50D",
                "Película de cine para luz de día. Grano finísimo, colores limpios y profundos.",
                c("#B8862E"), c("#1E1A16"),
                saturation = 1.08f, contrast = 0.28f, fade = 0.025f, temp = 0.12f,
                gamma = t(0.98f, 1f, 1.03f),
                shadowTint = t(0.42f, 0.50f, 0.55f), shadowAmt = 0.25f,
                highTint = t(0.60f, 0.54f, 0.44f), highAmt = 0.2f,
                grain = 0.12f, halation = 0.3f, bloom = 0.06f, vignette = 0.2f, lens = 0.85f
            ),
            FilmStock(
                "noche500t", "NOCHE", 500, "CINE TUNGSTENO 500T",
                "Para la noche de la ciudad: neones, faroles y sombras verdosas.",
                c("#1F3A44"), c("#7FE0D0"),
                saturation = 1.05f, contrast = 0.35f, fade = 0.05f, temp = -0.5f, tint = -0.15f,
                gamma = t(1.03f, 0.98f, 0.97f),
                shadowTint = t(0.22f, 0.62f, 0.58f), shadowAmt = 0.75f,
                highTint = t(0.68f, 0.52f, 0.38f), highAmt = 0.3f,
                grain = 0.45f, grainSize = 1.2f, halation = 0.7f, bloom = 0.25f, vignette = 0.35f
            ),
            FilmStock(
                "lomo100", "LOMO", 100, "JUGUETE PLÁSTICO",
                "Cámara de plástico: colores reventados, viñeta oscura y fugas de luz.",
                c("#C8362B"), c("#F2E64A"),
                saturation = 1.45f, contrast = 0.65f, fade = 0.02f, temp = 0.15f, tint = 0.05f,
                gamma = t(0.95f, 0.97f, 1.08f),
                shadowTint = t(0.40f, 0.40f, 0.62f), shadowAmt = 0.35f,
                highTint = t(0.64f, 0.60f, 0.40f), highAmt = 0.25f,
                grain = 0.35f, halation = 0.2f, vignette = 0.85f, leakChance = 0.6f, lens = 1.45f, damage = 0.4f
            ),
            FilmStock(
                "sepia100", "SEPIA", 100, "B/N VIRADO",
                "Blanco y negro virado al sepia, como las fotos del álbum de los abuelos.",
                c("#8A5A33"), c("#F3E2C4"),
                bw = true, bwMix = floatArrayOf(0.32f, 0.55f, 0.13f),
                contrast = 0.25f, fade = 0.07f, whitePoint = 0.93f,
                shadowTint = t(0.78f, 0.52f, 0.26f), shadowAmt = 0.75f,
                highTint = t(0.74f, 0.60f, 0.36f), highAmt = 0.7f,
                grain = 0.4f, grainSize = 1.2f, bloom = 0.08f, vignette = 0.5f, lens = 1.15f, damage = 0.6f
            ),
            FilmStock(
                "infrarrojo", "INFRARROJO", 400, "B/N INFRARROJO",
                "Hojas blancas como nieve, cielos negros. Un mundo que el ojo no ve.",
                c("#3A1D1D"), c("#FF6B57"),
                bw = true, bwMix = floatArrayOf(0.45f, 1.05f, -0.5f),
                contrast = 0.6f, fade = 0.02f,
                grain = 0.6f, grainSize = 1.4f, bloom = 0.35f, vignette = 0.4f, lens = 1.1f
            ),
            FilmStock(
                "ciano", "CIANOTIPO", 25, "IMPRESIÓN AL SOL",
                "Copia azul de hierro, como los planos antiguos.",
                c("#1F4E8C"), c("#E8F0FA"),
                bw = true, bwMix = floatArrayOf(0.30f, 0.59f, 0.11f),
                contrast = 0.35f, fade = 0.1f, whitePoint = 0.95f,
                shadowTint = t(0.0f, 0.25f, 1.0f), shadowAmt = 1.6f,
                highTint = t(0.28f, 0.46f, 0.85f), highAmt = 1.1f,
                grain = 0.25f, vignette = 0.45f, lens = 1.2f, damage = 0.2f
            ),
            FilmStock(
                "plata400", "PLATA", 400, "BLANCO Y NEGRO",
                "Blanco y negro clásico de reportaje. Grano visible, grises ricos.",
                c("#DCDCD6"), c("#151515"),
                bw = true, bwMix = floatArrayOf(0.30f, 0.56f, 0.14f),
                contrast = 0.42f, fade = 0.025f,
                highTint = t(0.53f, 0.51f, 0.48f), highAmt = 0.15f,
                grain = 0.55f, grainSize = 1.2f, halation = 0f, bloom = 0.05f, vignette = 0.32f
            ),
            FilmStock(
                "gris100", "GRIS", 100, "B/N GRANO FINO",
                "Blanco y negro finísimo y limpio. Muchos grises, nada de drama.",
                c("#9A9C98"), c("#111111"),
                bw = true, bwMix = floatArrayOf(0.27f, 0.60f, 0.13f),
                contrast = 0.3f, fade = 0.02f,
                grain = 0.22f, grainSize = 0.9f, halation = 0f, bloom = 0.04f, vignette = 0.25f, lens = 0.9f
            ),
            FilmStock(
                "orto25", "ORTO", 25, "B/N ORTOCROMÁTICO",
                "Ciega al rojo: labios y pecas oscuras, cielos blancos. Como los retratos de hace un siglo.",
                c("#5B4A3A"), c("#F2E9D8"),
                bw = true, bwMix = floatArrayOf(0.02f, 0.58f, 0.40f),
                contrast = 0.55f, fade = 0.03f, whitePoint = 0.97f,
                grain = 0.18f, grainSize = 0.9f, halation = 0f, bloom = 0.1f, vignette = 0.42f, lens = 1.15f, damage = 0.3f
            ),
            FilmStock(
                "funcion250", "FUNCIÓN", 250, "CINE B/N",
                "Negativo de cine en blanco y negro: cine negro de los 50, luces que brillan.",
                c("#2E2A26"), c("#E8C66A"),
                bw = true, bwMix = floatArrayOf(0.33f, 0.55f, 0.12f),
                contrast = 0.5f, fade = 0.04f,
                grain = 0.5f, grainSize = 1.3f, halation = 0f, bloom = 0.14f, vignette = 0.4f, lens = 1.05f, damage = 0.5f
            ),
            FilmStock(
                "calle1600", "CALLE", 1600, "B/N EMPUJADO",
                "Reportaje de noche empujado dos pasos. Grano de arena y contraste duro.",
                c("#C9B03A"), c("#141414"),
                bw = true, bwMix = floatArrayOf(0.40f, 0.48f, 0.12f),
                contrast = 0.7f, fade = 0.01f,
                grain = 0.8f, grainSize = 1.6f, halation = 0f, bloom = 0.1f, vignette = 0.45f, damage = 0.2f
            ),
            FilmStock(
                "niebla400", "NIEBLA", 400, "B/N SUAVE",
                "Grises lechosos, negros que nunca llegan a negro. Melancolía de domingo.",
                c("#B7B2A8"), c("#3A3A3A"),
                bw = true, bwMix = floatArrayOf(0.30f, 0.58f, 0.12f),
                contrast = -0.1f, fade = 0.13f, whitePoint = 0.9f,
                highTint = t(0.53f, 0.51f, 0.48f), highAmt = 0.12f,
                grain = 0.42f, grainSize = 1.2f, halation = 0f, bloom = 0.16f, vignette = 0.3f, lens = 1.2f
            ),
            FilmStock(
                "noir3200", "NOIR", 3200, "B/N FORZADO",
                "Forzado a 3200. Negros que se comen todo, grano grueso.",
                c("#141414"), c("#EDEDED"),
                bw = true, bwMix = floatArrayOf(0.55f, 0.38f, 0.07f),
                contrast = 0.88f, fade = 0.0f, whitePoint = 0.98f,
                grain = 0.95f, grainSize = 1.8f, halation = 0f, bloom = 0.15f, vignette = 0.55f, damage = 0.3f
            ),
        )

        fun byId(id: String?) = ALL.firstOrNull { it.id == id } ?: ALL[0]
    }
}
