# Rollo36

Cámara de rollo para Android. Diez carretes simulados, 36 exposiciones por rollo,
fotómetro de aguja, modo automático y manual, enfoque manual con resalte de bordes
y sonido mecánico sintetizado.

**Descarga:** la página del proyecto (GitHub Pages) tiene el botón para bajar el APK.

## Qué hace

- **10 carretes**: ORO 200, RETRATO 400, CINE 800T, DIAPOSITIVA 100, VERDE 400,
  CRUZADO 200, CADUCADO 400, INSTANTÁNEA, PLATA 400 (B/N) y NOIR 3200 (B/N forzado).
  Nombres propios, inspirados en familias de película, no en marcas.
- **Revelado** propio: curva característica por canal, desvanecido de negros, virado de
  sombras/luces, halación, bloom, viñeta y grano dependiente de los medios tonos.
- **Visor en vivo** con el color del carrete, grano animado y marcas de encuadre.
- **Modo A**: compensación EV, enfoque y balance de blancos. Toca para enfocar.
- **Modo M**: ISO y velocidad de obturación (si el teléfono lo soporta).
- **Enfoque manual en A y M**: anillo de ∞ a la distancia mínima, resalte de enfoque en rojo.
- **Fotómetro de aguja** ponderado al centro.
- **Contador de 36 fotos**, rebobinado al terminar o al cambiar de carrete.
- Sonidos de cortinilla, palanca de avance y rebobinado; vibración en cada clic.
- Extras: fecha naranja, marco de negativo o de instantánea, fugas de luz, revelar fotos de la galería.
- Disparo con teclas de volumen.

## Estructura

```
app/      código de la app (Kotlin, CameraX)
docs/     página web + Rollo36.apk (se publica con GitHub Pages)
.github/  compila y publica automáticamente
```

## Compilar

```
./gradlew assembleRelease
```

El flujo de GitHub Actions compila el APK firmado si existen los secretos
`KEYSTORE_B64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS` y `KEY_PASSWORD`; si no, publica
la página con el APK que ya está en `docs/`.
