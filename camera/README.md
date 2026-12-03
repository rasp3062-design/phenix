# Phenix Camera — виртуальная камера

Своя камера Phenix: в Zoom, Discord, Telegram, OBS и браузерах она называется **«Phenix Camera»**.
Это DirectShow-фильтр (обычная DLL, не драйвер ядра), поэтому подпись Microsoft не нужна.

Основа — открытый проект softcam (лицензия MIT, `LICENSE-softcam.txt`), версия
`fa38d892bd931b761588f9b7641ba49f006953f0`. Изменено: название камеры, собственный CLSID,
свои имена общей памяти (не конфликтует с другими камерами на softcam).

Сборка (делает GitHub Actions):
    msbuild camera\src\softcam\softcam.vcxproj /p:Configuration=Release /p:Platform=x64 /p:SolutionDir=camera\
    msbuild camera\src\softcam\softcam.vcxproj /p:Configuration=Release /p:Platform=Win32 /p:SolutionDir=camera\
Регистрация: regsvr32 PhenixCamera64.dll (и PhenixCamera32.dll для 32-битных программ).

Как ПК-агент отдаёт кадры: pc/camera.py → scCreateCamera / scSendFrame (кадр BGR, 24 бита, сверху вниз).
Ограничение: программы, которые видят только камеры Media Foundation (встроенное приложение
«Камера» Windows), её не увидят; для них позже добавим виртуальную камеру Windows 11.
