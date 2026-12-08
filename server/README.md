# Servicio de reportes de Citizen Security

## Recorrido en dos celulares

1. En el primer celular entra con una cuenta local, guarda un reporte y abre su detalle. Toca **Compartir reporte en línea**, revisa la copia y confirma el envío.
2. En el segundo entra con `admin/admin` y abre **Reportes en línea** en Inicio. La bandeja consulta automáticamente los reportes recientes del espacio. Toca un reporte para ver su folio y los datos compartidos.

La APK oficial ya incluye la dirección del servicio. La foto y el historial permanecen en el teléfono de origen.

## Activar los dispositivos del equipo

La instalación solicita acceso automáticamente al abrir la pantalla de envío o consulta. El primer uso muestra una solicitud pública para que el encargado identifique el teléfono. Cada instalación mantiene su credencial en el almacenamiento privado de Android. La cuenta académica `admin/admin` abre la interfaz de consulta. El permiso de lectura lo concede por separado el servidor a ese dispositivo.

Desde `server/cloudflare` con PowerShell, el encargado usa el mismo UUID de espacio en ambas aprobaciones. Confirma cada identificador en la pantalla del teléfono correspondiente antes de aprobarlo.

```powershell
./dispositivos.ps1 listar
$espacio = [guid]::NewGuid()
./dispositivos.ps1 aprobar -Id <UUID-DEL-EMISOR> -Espacio $espacio -Rol sender
./dispositivos.ps1 aprobar -Id <UUID-DEL-LECTOR> -Espacio $espacio -Rol reader
# Para retirar el permiso de un dispositivo:
./dispositivos.ps1 revocar -Id <UUID-DEL-DISPOSITIVO>
```

La aprobación dura mientras se conserve la instalación y el permiso esté vigente. Tras aprobar, deja que la app se actualice automáticamente o pulsa **Actualizar**. Cada clave de instalación da acceso solo a su rol y espacio. La base conserva el hash de la clave. Las solicitudes pendientes caducan a los 15 minutos. Si se reinstala la app o se borran sus datos, aprueba la instalación nueva.

## Desplegar o actualizar Cloudflare Workers y D1

El equipo utiliza un Worker con D1 para persistir los reportes. El archivo de despliegue `server/cloudflare/wrangler.deploy.json` queda fuera de Git. Se prepara a partir de `wrangler.jsonc` con el identificador real de D1 y de la cuenta. Para permitir nuevas solicitudes durante la activación configura `vars.ENROLLMENT_ENABLED` en `"true"`. Retira esa opción tras terminar las altas. Los teléfonos autorizados siguen teniendo acceso con las altas cerradas.

```powershell
npm exec --yes --package=wrangler@4.171.0 -- wrangler login --use-keyring --scopes account:read user:read workers:write workers_scripts:write d1:write
npm exec --yes --package=wrangler@4.171.0 -- wrangler d1 migrations apply DB --remote --config wrangler.deploy.json
npm exec --yes --package=wrangler@4.171.0 -- wrangler deploy --config wrangler.deploy.json
```

La app toma la URL pública de `citizenReportsServiceUrl` en `gradle.properties`. Si el equipo cambia de servidor, actualiza esa propiedad y vuelve a compilar. Usa HTTPS y una base persistente. Reserva un espacio separado para datos sintéticos de aceptación.

## Pruebas y servidor de referencia

El servidor Python con SQLite implementa el mismo contrato. Úsalo con datos sintéticos en la máquina de pruebas y un proxy HTTPS para conexiones de Android. Desde la raíz del proyecto:

```powershell
$db = Join-Path $env:TEMP 'citizen-reportes.sqlite'
python -m server --db $db serve --enrollment
python -B -m unittest -v server.test_app
npm install --prefix .gradle/d1-tests --no-audit --no-fund wrangler@4.171.0
$env:NODE_PATH = (Resolve-Path .gradle/d1-tests/node_modules).Path
node --test server/cloudflare/test_worker.mjs
```

En otra terminal, `python -m server --db <ruta> devices` muestra las solicitudes. Usa `approve-device --device-id <UUID> --workspace <UUID> --role sender|reader` y `revoke-device --device-id <UUID>` para administrar los permisos.

## Contrato

| Método y ruta | Resultado |
| --- | --- |
| `POST /api/v1/dispositivos` | `202` con la solicitud pendiente, `200` con el rol vigente o `403` si la instalación carece de acceso y las altas están cerradas, o se revocó el acceso |
| `PUT /api/v1/reportes/<folio>` | Solo emisor. `201` al crear, `200` al repetir el mismo contenido y `409` si ese folio ya tiene datos distintos |
| `GET /api/v1/reportes/<folio>` | Solo lector. `200` con el reporte o `404` cuando el folio no existe en su espacio |
| `GET /api/v1/reportes` | Solo lector. `200` con hasta 50 reportes recientes de su espacio |

Todas las rutas usan un token privado de instalación. Los códigos manuales emitidos para las versiones anteriores siguen siendo válidos hasta su vencimiento o revocación. Un reporte compartido contiene folio, tipo, prioridad, descripción, fecha, referencia y punto si se ha confirmado. Las rutas de consulta no escriben cambios en la base.
