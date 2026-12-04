# Servicio de reportes de Citizen Security

El servicio registra copias de reportes en un archivo SQLite. Dos dispositivos con códigos del mismo espacio pueden recuperar esos reportes. Los códigos de otro espacio tienen su propia lista de folios.

## Prueba local en Windows

Se necesita Python 3. Ejecuta estos comandos desde la raíz del proyecto. Conserva el archivo SQLite fuera de Git.

```powershell
$db = Join-Path $env:TEMP 'citizen-reportes.sqlite'
$espacio = [guid]::NewGuid().ToString()
python -m server --db $db issue --workspace $espacio
python -m server --db $db issue --workspace $espacio
python -m server --db $db serve --port 8765
```

Cada comando de emisión devuelve un código y su identificador. Guarda el código en un lugar privado. SQLite conserva solo el hash del código y la fecha de vencimiento. Entrega un código distinto a cada dispositivo autorizado del mismo espacio. Los códigos vigentes se pueden revocar con `python -m server --db $db revoke --token-id <identificador>`.

El servidor de pruebas escucha en `127.0.0.1:8765`. Desde un emulador de Android la máquina anfitriona se alcanza mediante `10.0.2.2`. Usa datos sintéticos al probar HTTP. Para alojar el servicio, usa HTTPS, una base persistente con acceso privado y límites de tiempo y tamaño de petición en el proxy. La función WSGI `server.app.create_app(ruta)` sirve como punto de entrada. Evita registrar cabeceras de autorización, cuerpos o URLs completas con folios.

Para el despliegue, el archivo SQLite y su diario WAL deben estar en un volumen local persistente del servidor. El servicio usa una sola base por instalación. Usa un directorio privado, y aplica límites de conexiones y peticiones en el proxy HTTPS.

## Usar el servicio desde la app

1. Inicia sesión con una cuenta local Android y abre **Reportes guardados**.
2. En el detalle toca **Revisar copia en línea**. Revisa el texto y la ubicación, escribe la URL base HTTPS y el código del dispositivo y confirma **Enviar copia al servicio**.
3. En el segundo dispositivo inicia sesión con una cuenta local. Ve a **Reportes en línea** y consulta el folio con su propio código del mismo espacio.

Los códigos se administran desde el servidor. La app los pide para cada sesión de uso y los limpia al salir de la pantalla. El código representa acceso a todo un espacio, por lo que solo debe entregarse a personas autorizadas para consultar sus copias. Habilita un espacio de prueba con datos sintéticos al verificar un despliegue.

## Contrato

Todas las rutas requieren `Authorization: Bearer <código>`. El espacio se resuelve a partir del código en el servidor.

| Método y ruta | Resultado |
| --- | --- |
| `PUT /api/v1/reportes/<folio>` | `201` si se crea, `200` si se repite el mismo contenido, `409` si el folio ya tiene otro contenido en el espacio |
| `GET /api/v1/reportes/<folio>` | `200` con el reporte, `404` si el folio no se encuentra en el espacio |
| `GET /api/v1/reportes` | `200` con `{"reports":[...]}` y un máximo de 50 reportes recientes |

El folio es un UUID en minúsculas. El cuerpo JSON del `PUT` contiene `type`, `priority`, `description`, `occurredAtSeconds`, `occurredAtNanos`, `locationReference`, `latitude` y `longitude`. Las coordenadas se envían juntas o ambas como `null` con una referencia. La respuesta añade `id`. Las fotos, el historial y los cambios de estado siguen en el dispositivo.

## Pruebas

```powershell
python -B -m unittest -v server.test_app
```
