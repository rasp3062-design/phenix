# Создаёт постоянный ключ подписи Phenix для Android и по очереди кладёт в буфер обмена два значения для секретов GitHub.
# Ключ и пароль остаются только в папке на этом компьютере. Потеряете их — телефоны снова не смогут обновляться.
param([string]$Dir = (Join-Path ([Environment]::GetFolderPath('MyDocuments')) 'Phenix-key'), [switch]$NoClipboard)
$ErrorActionPreference = 'Stop'
$jks = Join-Path $Dir 'phenix.jks'; $txt = Join-Path $Dir 'password.txt'
if (Test-Path $jks) { Write-Host "Ключ уже есть: $jks. Новый не создаю." }
else {
    $keytool = @("$env:ProgramFiles\Android\Android Studio\jbr\bin\keytool.exe", "$env:JAVA_HOME\bin\keytool.exe") | Where-Object { Test-Path $_ } | Select-Object -First 1
    if (-not $keytool) { throw 'Не найден keytool: установите Android Studio.' }
    New-Item -ItemType Directory -Force $Dir | Out-Null
    $b = New-Object byte[] 24; $rng = [Security.Cryptography.RandomNumberGenerator]::Create(); $rng.GetBytes($b); $rng.Dispose()
    $env:PHENIX_NEW_PASS = -join ($b | ForEach-Object { $_.ToString('x2') })
    try {
        [IO.File]::WriteAllText($txt, $env:PHENIX_NEW_PASS)
        $ErrorActionPreference = 'Continue'      # keytool пишет обычные сообщения в поток ошибок
        & $keytool -genkeypair -keystore $jks -storetype PKCS12 -alias phenix -keyalg RSA -keysize 4096 -validity 10950 -dname 'CN=Phenix' -storepass:env PHENIX_NEW_PASS
        $code = $LASTEXITCODE; $ErrorActionPreference = 'Stop'
        if ($code -ne 0) { throw "keytool: код $code" }
    } finally { Remove-Item Env:PHENIX_NEW_PASS -ErrorAction SilentlyContinue }
    Write-Host "Ключ создан: $Dir"
}
if ($NoClipboard) { return }
Set-Clipboard ([Convert]::ToBase64String([IO.File]::ReadAllBytes($jks)))
Read-Host 'В буфере КЛЮЧ. Вставьте его в секрет PHENIX_KEYSTORE_B64 на GitHub и нажмите Enter здесь' | Out-Null
Set-Clipboard ([IO.File]::ReadAllText($txt))
Read-Host 'В буфере ПАРОЛЬ. Вставьте его в секрет PHENIX_KS_PASS и нажмите Enter здесь' | Out-Null
Set-Clipboard ' '
Write-Host "Готово, буфер очищен. Скопируйте папку $Dir на флешку: без неё обновления потом не выпустить."
