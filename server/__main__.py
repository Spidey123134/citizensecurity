"""Herramienta local del servidor y administración de códigos de acceso."""

import argparse
import json
import sqlite3
from wsgiref.simple_server import WSGIRequestHandler, make_server

from .app import (
    DEVICE_ROLES, approve_device, create_app, initialize, issue_token, list_pending_devices,
    revoke_device, revoke_token,
)


class QuietHandler(WSGIRequestHandler):
    def log_request(self, code="-", size="-"):
        # Evitar registrar los folios que llegan en las rutas.
        return


def main():
    parser = argparse.ArgumentParser(description="Servicio de reportes Citizen Security")
    parser.add_argument("--db", required=True, help="Ruta del archivo SQLite fuera del repositorio")
    commands = parser.add_subparsers(dest="command", required=True)
    serve = commands.add_parser("serve", help="Servidor de pruebas disponible en 127.0.0.1")
    serve.add_argument("--port", type=int, default=8765)
    serve.add_argument("--enrollment", action="store_true", help="Abre solicitudes de dispositivos nuevos")
    issue = commands.add_parser("issue", help="Emite un código para el espacio indicado")
    issue.add_argument("--workspace", required=True, help="UUID del espacio compartido")
    issue.add_argument("--days", type=int, default=90, help="Vigencia del código")
    revoke = commands.add_parser("revoke", help="Revoca un código por su identificador público")
    revoke.add_argument("--token-id", required=True)
    commands.add_parser("devices", help="Lista solicitudes de dispositivos por aprobar")
    approve = commands.add_parser("approve-device", help="Autoriza un dispositivo en un espacio")
    approve.add_argument("--device-id", required=True)
    approve.add_argument("--workspace", required=True, help="UUID del espacio compartido")
    approve.add_argument("--role", required=True, choices=sorted(DEVICE_ROLES))
    remove = commands.add_parser("revoke-device", help="Revoca el acceso de un dispositivo")
    remove.add_argument("--device-id", required=True)
    options = parser.parse_args()
    try:
        if options.command == "serve":
            application = create_app(options.db, enrollment_enabled=options.enrollment)
            with make_server("127.0.0.1", options.port, application, handler_class=QuietHandler) as server:
                print(f"Servidor de pruebas en http://127.0.0.1:{server.server_port}", flush=True)
                server.serve_forever()
            return
        initialize(options.db)
        if options.command == "issue":
            print(json.dumps(issue_token(options.db, options.workspace, options.days)))
        elif options.command == "revoke":
            if not revoke_token(options.db, options.token_id):
                parser.error("El código no existe o ya está revocado.")
            print("Código revocado.")
        elif options.command == "devices":
            print(json.dumps(list_pending_devices(options.db)))
        elif options.command == "approve-device":
            if not approve_device(options.db, options.device_id, options.workspace, options.role):
                parser.error("La solicitud ya no está pendiente.")
            print("Dispositivo autorizado.")
        else:
            if not revoke_device(options.db, options.device_id):
                parser.error("El dispositivo no existe o ya está revocado.")
            print("Dispositivo revocado.")
    except KeyboardInterrupt:
        return
    except (ValueError, OSError, sqlite3.Error):
        parser.exit(1, "No se pudo realizar la operación. Verifica la ruta, el puerto o el identificador.\n")


if __name__ == "__main__":
    main()
