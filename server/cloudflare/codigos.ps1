param(
    [Parameter(Mandatory)][ValidateSet('emitir','revocar')][string]$Accion,
    [guid]$Espacio = [guid]::Empty,
    [guid]$Id = [guid]::Empty,
    [ValidateRange(1,365)][int]$Dias = 90,
    [switch]$Local
)

$ErrorActionPreference = 'Stop'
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

if ($Accion -eq 'emitir') {
    if ($Espacio -eq [guid]::Empty) { throw 'Indica un UUID de espacio con -Espacio.' }
    $bytes = [Security.Cryptography.RandomNumberGenerator]::GetBytes(32)
    $codigo = [Convert]::ToBase64String($bytes).TrimEnd('=').Replace('+','-').Replace('/','_')
    $digest = [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData(
        [Text.Encoding]::ASCII.GetBytes($codigo)
    )).ToLowerInvariant()
    $Id = [guid]::NewGuid()
    $vencimiento = [DateTimeOffset]::UtcNow.AddDays($Dias)
    $expiresAt = $vencimiento.ToUnixTimeSeconds()
    $consulta = "INSERT INTO access_tokens (token_id, workspace_id, token_digest, expires_at) VALUES ('$Id', '$Espacio', '$digest', $expiresAt) RETURNING token_id"
} else {
    if ($Id -eq [guid]::Empty) { throw 'Indica el UUID del código con -Id.' }
    $revokedAt = [DateTimeOffset]::UtcNow.ToUnixTimeSeconds()
    $consulta = "UPDATE access_tokens SET revoked_at = $revokedAt WHERE token_id = '$Id' AND revoked_at IS NULL RETURNING token_id"
}

$respuesta = npm exec --yes --package=wrangler@4.171.0 -- wrangler d1 execute DB @database --config $config --command $consulta --json
if ($LASTEXITCODE) { throw 'Wrangler no pudo actualizar los códigos.' }
$operaciones = $respuesta | ConvertFrom-Json
if (@($operaciones).Count -ne 1 -or !$operaciones[0].success) {
    throw 'D1 no confirmó la operación.'
}
if (@($operaciones[0].results).Count -ne 1 -or $operaciones[0].results[0].token_id -ne "$Id") {
    throw 'No se modificó el código. Verifica si el identificador existe y aún no se ha revocado.'
}

if ($Accion -eq 'emitir') {
    [pscustomobject]@{ Id = $Id; Espacio = $Espacio; Codigo = $codigo; VenceUTC = $vencimiento }
} else {
    Write-Output "Código revocado: $Id"
}
