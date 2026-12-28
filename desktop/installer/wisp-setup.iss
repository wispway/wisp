; Wisp Windows Multi-Language Installer (Inno Setup 6)
; Automatically matches Windows OS language (Simplified Chinese / English) and supports seamless in-place upgrades.

#ifndef AppVersion
  #define AppVersion "2.7.0"
#endif
#ifndef SourceDir
  #define SourceDir "..\build\compose\binaries\main\app\Wisp"
#endif
#ifndef OutputDir
  #define OutputDir "..\build\compose\binaries\main\setup"
#endif
#ifndef IconPath
  #define IconPath "..\src\main\resources\icons\wisp.ico"
#endif

[Setup]
AppId={{8D7E4E5A-3C42-4B7A-9F5B-5B8E1C4A9B21}
AppName=Wisp
AppVersion={#AppVersion}
AppVerName=Wisp {#AppVersion}
AppPublisher=Wisp
AppPublisherURL=https://wispway.github.io/wisp/
AppSupportURL=https://github.com/wispway/wisp/issues
AppUpdatesURL=https://github.com/wispway/wisp/releases
DefaultDirName={autopf}\Wisp
DefaultGroupName=Wisp
DisableProgramGroupPage=yes
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
PrivilegesRequired=lowest
PrivilegesRequiredOverridesAllowed=dialog
OutputDir={#OutputDir}
OutputBaseFilename=Wisp-{#AppVersion}-windows-x64-setup
SetupIconFile={#IconPath}
UninstallDisplayIcon={app}\Wisp.exe
UninstallDisplayName=Wisp
WizardStyle=modern
Compression=lzma2/max
SolidCompression=yes
ShowLanguageDialog=auto
UsePreviousLanguage=no
CloseApplications=yes
CloseApplicationsFilter=Wisp.exe,sing-box.exe
RestartApplications=no

[Languages]
Name: "english"; MessagesFile: "compiler:Default.isl"
Name: "chinesesimplified"; MessagesFile: "ChineseSimplified.isl"

[CustomMessages]
english.CreateDesktopIcon=Create a desktop shortcut
english.AdditionalIcons=Additional shortcuts:
english.LaunchAfterInstall=Launch Wisp after installation

[Tasks]
Name: "desktopicon"; Description: "{cm:CreateDesktopIcon}"; GroupDescription: "{cm:AdditionalIcons}"

[Files]
Source: "{#SourceDir}\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs

[Icons]
Name: "{autoprograms}\Wisp"; Filename: "{app}\Wisp.exe"
Name: "{autodesktop}\Wisp"; Filename: "{app}\Wisp.exe"; Tasks: desktopicon

[Run]
Filename: "{app}\Wisp.exe"; Description: "{cm:LaunchAfterInstall}"; Flags: nowait postinstall skipifsilent
Filename: "{app}\Wisp.exe"; Flags: nowait skipifnotsilent runasoriginaluser; Check: IsWispUpdate

[Code]
function OpenProcess(Access: LongWord; Inherit: Boolean; PID: LongWord): THandle;
  external 'OpenProcess@kernel32.dll stdcall';
function WaitForSingleObject(Handle: THandle; Milliseconds: LongWord): LongWord;
  external 'WaitForSingleObject@kernel32.dll stdcall';
function CloseHandle(Handle: THandle): Boolean;
  external 'CloseHandle@kernel32.dll stdcall';

function UpdatePID: Integer;
begin
  Result := StrToIntDef(ExpandConstant('{param:WISPUPDATEPID|0}'), 0);
end;

function IsWispUpdate: Boolean;
begin
  Result := WizardSilent and (UpdatePID > 0);
end;

// Give the app time to restore system proxy settings and stop its engine. A
// generic unattended installation must not launch the GUI in a service session.
function PrepareToInstall(var NeedsRestart: Boolean): String;
var
  Parent: THandle;
begin
  Result := '';
  if not IsWispUpdate then Exit;
  Parent := OpenProcess($00100000, False, UpdatePID); // SYNCHRONIZE
  if Parent = 0 then Exit; // already exited
  try
    if WaitForSingleObject(Parent, 60000) <> 0 then
      Result := 'Wisp is still shutting down. Please retry the update.';
  finally
    CloseHandle(Parent);
  end;
end;
