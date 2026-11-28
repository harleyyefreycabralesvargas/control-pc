<div align="center">

<img src="docs/icon.svg" width="128" alt="Ícono de HC Control">

# HC Control

**Controla el PC desde el teléfono. App Android + agente Node en el PC (protocolo cifrado).**

<img alt="licencia MIT" src="https://img.shields.io/badge/licencia%20MIT-2ea44f?style=flat-square"> <img alt="Android 10+" src="https://img.shields.io/badge/Android%2010%2B-3DDC84?style=flat-square&logo=android&logoColor=white"> <img alt="Kotlin" src="https://img.shields.io/badge/Kotlin-7F52FF?style=flat-square&logo=kotlin&logoColor=white"> <img alt="Jetpack Compose" src="https://img.shields.io/badge/Jetpack%20Compose-4285F4?style=flat-square&logo=jetpackcompose&logoColor=white"> <img alt="Node.js" src="https://img.shields.io/badge/Node.js-339933?style=flat-square&logo=nodedotjs&logoColor=white">

</div>

## La familia HC

HC Control forma parte de la familia de apps **HC**: apps Android hechas con Kotlin y Jetpack Compose, cada una con su propio repositorio.

## Estructura

- `agente/`: Agente de Windows (Node) que recibe las órdenes del teléfono
- `android/`: App Android (Kotlin + Jetpack Compose)
- `docs/`: Recursos de la documentación (ícono, capturas)

## Compilar la app

1. Abre `android/` en Android Studio, o crea `android/local.properties` con `sdk.dir=<ruta de tu SDK>`.
2. Versión de pruebas: `cd android && ./gradlew assembleDebug` (en Windows `gradlew.bat assembleDebug`).
3. Versión release: copia `android/keystore.properties.example` como `android/keystore.properties` y rellénalo con **tu** llave de firma (nunca la subas).

## Agente del PC

```bash
cd agente
npm install
npm start   # = node agente.js
```

## Pruebas

La lógica (cuentas, fechas, reglas) vive en objetos puros con pruebas JVM:

```bash
cd android && ./gradlew testDebugUnitTest
```

## Privacidad

Este repositorio no incluye llaves de firma, archivos `.env`, contraseñas ni datos personales; el `.gitignore` los deja fuera.

## Licencia

[MIT](LICENSE)
