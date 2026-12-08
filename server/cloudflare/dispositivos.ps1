#Requires -Version 7.0
param(
    [Parameter(Mandatory)][ValidateSet('listar','aprobar','revocar')][string]$Accion,
    [guid]$Id = [guid]::Empty,
    [guid]$Espacio = [guid]::Empty,
    [ValidateSet('sender','reader')][string]$Rol,
    [switch]$Local
)

$ErrorActionPreference = 'Stop'
$pendiente = 'role IS NULL AND revoked_at IS NULL AND created_at > unixepoch() - 900'
switch ($Accion) {
    'listar' {
        $consulta = "SELECT device_id, created_at FROM managed_devices WHERE $pendiente ORDER BY created_at, device_id"
    }
    'aprobar' {
        if ($Id -eq [guid]::Empty) { throw 'Indica el UUID del dispositivo con -Id.' }
        if ($Espacio -eq [guid]::Empty) { throw 'Indica el UUID del espacio con -Espacio.' }
        if (!$Rol) { throw 'Indica -Rol sender o -Rol reader.' }
        $rolSql = $Rol.ToLowerInvariant()
        $consulta = "UPDATE managed_devices SET workspace_id = '$Espacio', role = '$rolSql' WHERE device_id = '$Id' AND $pendiente RETURNING device_id, workspace_id, role"
    }
    'revocar' {
        if ($Id -eq [guid]::Empty) { throw 'Indica el UUID del dispositivo con -Id.' }
        $consulta = "UPDATE managed_devices SET revoked_at = unixepoch() WHERE device_id = '$Id' AND revoked_at IS NULL AND role IS NOT NULL RETURNING device_id, revoked_at"
    }
}

if ($Local) {
    $config = Join-Path $PSScriptRoot 'wrangler.jsonc'
    $database = @('--local', '--persist-to', (Join-Path $PSScriptRoot '.wrangler/state'))
} else {
    $config = Join-Path $PSScriptRoot 'wrangler.deploy.json'
    if (!(Test-Path -LiteralPath $config)) {
        throw 'Primero configura wrangler.deploy.json según server/README.md.'
    }
    $database = @('--remote')
}

$respuesta = npm exec --yes --package=wrangler@4.171.0 -- wrangler d1 execute DB @database --config $config --command $consulta --json
if ($LASTEXITCODE) { throw 'Wrangler no pudo procesar la solicitud de dispositivos.' }
$operaciones = @($respuesta | ConvertFrom-Json)
if ($operaciones.Count -ne 1 -or !$operaciones[0].success) {
    throw 'D1 no confirmó la operación.'
}
$filas = @($operaciones[0].results)

if ($Accion -eq 'listar') {
    $filas | ForEach-Object {
        [pscustomobject]@{
            Id = [guid]$_.device_id
            SolicitadoUTC = [DateTimeOffset]::FromUnixTimeSeconds($_.created_at)
        }
    }
} else {
    if ($filas.Count -ne 1 -or $filas[0].device_id -ne "$Id") {
        throw 'No se modificó el dispositivo. Verifica su identificador y su estado actual.'
    }
    if ($Accion -eq 'aprobar') {
        [pscustomobject]@{ Id = $Id; Estado = 'aprobado'; Espacio = [guid]$filas[0].workspace_id; Rol = $filas[0].role }
    } else {
        [pscustomobject]@{ Id = $Id; Estado = 'revocado'; RevocadoUTC = [DateTimeOffset]::FromUnixTimeSeconds($filas[0].revoked_at) }
    }
}
