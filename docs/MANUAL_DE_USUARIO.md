# Manual de instalación y usuario de Alerta Texcoco

[Volver a la página principal](../README.md#descarga-y-manual-de-alerta-texcoco) · [Descargar el manual académico 0.7.1 en Word](https://raw.githubusercontent.com/Spidey123134/citizensecurity/main/docs/Manual-de-instalacion-y-usuario-0.7.1.docx)

## Instalar la aplicación en Android

1. Usa Android 8.0 (API 26) o posterior, con espacio libre para la aplicación y sus datos. La vista de mapa requiere OpenGL ES 3.0 y conexión para cargar la cartografía.
2. [Descarga la APK oficial 0.7.3](https://github.com/Spidey123134/citizensecurity/releases/download/v0.7.3-oficial/citizensecurity-0.7.3-academico.apk) o abre [la publicación con sus archivos de verificación](https://github.com/Spidey123134/citizensecurity/releases/tag/v0.7.3-oficial).
3. Abre el archivo en Descargas. Si Android solicita permiso para instalar desde el navegador o gestor de archivos, habilítalo para esa aplicación, vuelve al instalador y toca **Instalar**. Al terminar puedes retirar ese permiso.
4. Toca **Abrir** y comprueba que aparece la pantalla de bienvenida.

Si Android rechaza una actualización por incompatibilidad de firma, conserva la instalación y sus datos. Usa otro dispositivo de prueba si necesitas instalar una APK firmada con otro certificado.

El expediente académico documenta el corte 0.7.1. Su [APK de demostración 0.7.1](https://github.com/Spidey123134/citizensecurity/releases/download/v0.7.1/CitizenSecurity-0.7.1-debug.apk) usa firma de depuración y se instala en un dispositivo de pruebas sin otra edición incompatible.

## Entrar y registrar un incidente

1. Selecciona **Acceso académico sin cuenta** para explorar el flujo local con datos ficticios. Si necesitas una cuenta local, toca **Crear cuenta**, completa los campos y vuelve a **Iniciar sesión**.
2. En **Inicio**, abre **Reportar un incidente**. Selecciona la categoría y la prioridad, describe lo ocurrido y adjunta una foto si hace falta.
3. Abre la selección de ubicación. Habilita **Ubicación** en Android, concede ubicación precisa y confirma el punto del incidente dentro del radio permitido.
4. Revisa el contenido antes de **Guardar**. Anota el folio que aparece en el recibo.
5. Ve a **Reportes guardados**, busca el folio y abre el detalle. Usa **Mapa de reportes** para consultar los puntos disponibles. Desde el detalle puedes generar una ficha PDF cuando el reporte lo permite.

Si falla un permiso, revisa los ajustes de Alerta Texcoco. Si se interrumpe el guardado, consulta primero si el folio o el recibo ya existe. El historial permanece en el teléfono.

## Consultar una copia en línea en 0.7.3

Con una cuenta local, abre un reporte guardado y selecciona **Revisar copia en línea**. Revisa el contenido antes de confirmar el envío. Desde otro dispositivo, usa **Reportes en línea** y consulta el folio con un código del mismo espacio. El responsable del espacio proporciona la URL HTTPS y el código. Las fotos y el historial permanecen en el teléfono. [Configuración de la versión oficial](https://github.com/Spidey123134/citizensecurity/releases/tag/v0.7.3-oficial).

## Proyectar durante la exposición

Conecta por USB un teléfono desbloqueado, acepta la depuración USB y abre **Abrir-demo.cmd** en Windows. Abre Alerta Texcoco desde el teléfono. El lanzador muestra su pantalla y permite hacer el recorrido en el propio teléfono. [Lanzador y guía de proyección](https://github.com/Spidey123134/citizensecurity/tree/codex/demo-proyeccion/demo/proyeccion).
