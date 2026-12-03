; Phenix — установщик для Windows (Inno Setup 6.1+).
; Собирается автоматически в GitHub Actions (.github/workflows/build.yml), вручную: iscc installer\Phenix.iss

#define AppName "Phenix"
#define AppVersion GetEnv("PHENIX_VERSION") != "" ? GetEnv("PHENIX_VERSION") : "1.0.0"
#define AppExe "Phenix-PC.exe"

[Setup]
AppId={{6F3C2A1E-4B7D-4E8A-9C21-5A1E0F3D7B90}
AppName={#AppName}
AppVersion={#AppVersion}
AppPublisher={#AppName}
DefaultDirName={autopf}\{#AppName}
DefaultGroupName={#AppName}
DisableProgramGroupPage=yes
OutputDir=..\dist
OutputBaseFilename=Phenix-Setup
Compression=lzma2
SolidCompression=yes
WizardStyle=modern
; Камера и микрофон ставятся в систему — нужны права администратора
PrivilegesRequired=admin
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
UninstallDisplayIcon={app}\{#AppExe}
SetupIconFile=..\assets\phenix.ico
CloseApplications=yes

[Languages]
Name: "ru"; MessagesFile: "compiler:Languages\Russian.isl"

[Tasks]
Name: "camera"; Description: "Phenix Camera — телефон как веб-камера (входит в установщик, интернет не нужен)"; GroupDescription: "Драйверы:"
Name: "drivers"; Description: "Я согласен: скачать через интернет и установить драйвер микрофона VB-CABLE (телефон как микрофон)"; GroupDescription: "Драйверы:"
Name: "autostart"; Description: "Запускать Phenix при входе в Windows (связь с телефоном восстановится сама после перезагрузки)"; GroupDescription: "Дополнительно:"
Name: "desktopicon"; Description: "Значок на рабочем столе"; GroupDescription: "Дополнительно:"

[Files]
Source: "..\dist\{#AppExe}"; DestDir: "{app}"; Flags: ignoreversion
; Своя виртуальная камера: регистрируется при установке и снимается с регистрации при удалении (флаг regserver)
Source: "..\dist\PhenixCamera64.dll"; DestDir: "{app}\drivers"; Flags: ignoreversion regserver 64bit; Tasks: camera
Source: "..\dist\PhenixCamera32.dll"; DestDir: "{app}\drivers"; Flags: ignoreversion regserver 32bit; Tasks: camera
Source: "..\camera\LICENSE-softcam.txt"; DestDir: "{app}\drivers"; Tasks: camera

[Icons]
Name: "{group}\{#AppName}"; Filename: "{app}\{#AppExe}"
Name: "{group}\Подключить телефон (QR)"; Filename: "{app}\{#AppExe}"; Parameters: "--pair"
Name: "{autodesktop}\{#AppName}"; Filename: "{app}\{#AppExe}"; Tasks: desktopicon

[Run]
Filename: "{app}\{#AppExe}"; Parameters: "--install"; Flags: runhidden waituntilterminated runasoriginaluser; Tasks: autostart
Filename: "{app}\{#AppExe}"; Parameters: "--pair"; Description: "Запустить Phenix и подключить телефон (откроется QR-код)"; Flags: postinstall nowait runasoriginaluser

[UninstallRun]
Filename: "{sys}\taskkill.exe"; Parameters: "/F /IM {#AppExe}"; Flags: runhidden; RunOnceId: "PhenixKill"
Filename: "{app}\{#AppExe}"; Parameters: "--uninstall"; Flags: runhidden waituntilterminated; RunOnceId: "PhenixAutostart"

[Code]
const
  { Микрофон: VB-CABLE с официального сайта VB-Audio (бесплатно для личного использования) }
  MicUrl = 'https://download.vb-audio.com/Download_CABLE/VBCABLE_Driver_Pack45.zip';

var
  DownloadPage: TDownloadWizardPage;

function OnDownloadProgress(const Url, FileName: String; const Progress, ProgressMax: Int64): Boolean;
begin
  Result := True;
end;

procedure InitializeWizard;
begin
  DownloadPage := CreateDownloadPage('Драйвер микрофона', 'Скачиваю VB-CABLE с сайта VB-Audio…', @OnDownloadProgress);
end;

function NextButtonClick(CurPageID: Integer): Boolean;
begin
  Result := True;
  if (CurPageID = wpReady) and WizardIsTaskSelected('drivers') then
  begin
    DownloadPage.Clear;
    { Третий параметр — SHA-256 файла: впишите его, чтобы установщик проверял, что файл не подменён }
    DownloadPage.Add(MicUrl, 'vbcable.zip', '');
    DownloadPage.Show;
    try
      try
        DownloadPage.Download;
      except
        if MsgBox('Не удалось скачать драйвер микрофона: ' + GetExceptionMessage + #13#10#13#10 +
                  'Продолжить без него? Камера Phenix всё равно установится, а микрофон можно добавить позже, переустановив Phenix.',
                  mbConfirmation, MB_YESNO) = IDNO then
          Result := False;
      end;
    finally
      DownloadPage.Hide;
    end;
  end;
end;

procedure InstallMic;
var
  Code: Integer;
  Tmp, Ps, Cmd: String;
begin
  Tmp := ExpandConstant('{tmp}');
  if not FileExists(Tmp + '\vbcable.zip') then Exit;
  Ps := ExpandConstant('{sys}\WindowsPowerShell\v1.0\powershell.exe');
  Cmd := '-NoProfile -ExecutionPolicy Bypass -Command "Expand-Archive -Force -Path ''' + Tmp + '\vbcable.zip'' -DestinationPath ''' + Tmp + '\vbcable''"';
  Exec(Ps, Cmd, '', SW_HIDE, ewWaitUntilTerminated, Code);
  if FileExists(Tmp + '\vbcable\VBCABLE_Setup_x64.exe') then
    Exec(Tmp + '\vbcable\VBCABLE_Setup_x64.exe', '-i -h', Tmp + '\vbcable', SW_HIDE, ewWaitUntilTerminated, Code);
end;

procedure CurStepChanged(CurStep: TSetupStep);
begin
  if (CurStep = ssPostInstall) and WizardIsTaskSelected('drivers') then
  begin
    WizardForm.StatusLabel.Caption := 'Устанавливаю драйвер микрофона…';
    InstallMic;
  end;
end;
