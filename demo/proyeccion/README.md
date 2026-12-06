# Proyectar Alerta Texcoco desde un teléfono

Usa este lanzador de Windows para mostrar el teléfono por USB. Abre una ventana de solo visualización. Los toques se hacen en el teléfono y la proyección sale sin audio.

1. Instala la [APK oficial 0.7.3](https://github.com/Spidey123134/citizensecurity/releases/tag/v0.7.3-oficial) en el teléfono de prueba.
2. Guarda [Abrir-demo.cmd](./Abrir-demo.cmd) en la computadora. En el primer arranque descarga y comprueba el paquete x64 de [scrcpy 5.0.1 de Genymobile](https://github.com/Genymobile/scrcpy/releases/tag/v5.0.1). Si ya tienes la carpeta `scrcpy-win64-v5.0.1` de la herramienta original, coloca el archivo a su lado para reutilizarla.
3. Conecta un teléfono desbloqueado mediante un cable USB de datos. Activa la depuración USB en el dispositivo de prueba y acepta el aviso en el teléfono. Haz doble clic en **Abrir-demo.cmd**.
4. Comprueba que se vea el inicio de Android y abre Alerta Texcoco. Para exponer, usa **Acceso académico sin cuenta** y un reporte de ejemplo.

Si vas a exponer sin internet, ejecútalo una vez en la computadora antes de la clase para dejar listo scrcpy. La proyección por USB funciona sin internet. Para cargar mapas y usar reportes en línea desde la app pueden hacer falta conexión y configuración.

## Crear cuenta

1. En la pantalla de bienvenida toca **Crear cuenta**.
2. Escribe un usuario de 3 a 30 letras sin acentos, números o guiones bajos y una contraseña de 15 a 128 caracteres. Toca **Registrarse**.
3. La app vuelve a la pantalla de acceso. Escribe tu contraseña y toca **Iniciar sesión**.

La cuenta se guarda en el teléfono. Para probar reportes en línea también se necesita el código del espacio del equipo. Para la exposición, usa un usuario de prueba y escribe la contraseña antes de proyectar esa pantalla.

## Si la pantalla se queda negra

- Si también se ve negro el inicio de Android, comprueba el cable, el estado de la conexión y la ventana. El lanzador usa H.264 y procesamiento de video por software para reducir problemas de los controladores gráficos en Windows.
- Si ves el inicio y se oculta solo un diálogo protegido de Android, complétalo en el teléfono. Para exponer el flujo principal puedes usar la grabación de la diapositiva 24.

Este lanzador abre la proyección. La instalación y el registro se hacen directamente en Android.
