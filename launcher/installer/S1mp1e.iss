; S1mp1e installer (Inno Setup 6) for the Rust launcher. Keep this file UTF-8 WITH a BOM (ISCC reads it as ANSI
; otherwise); scripts\build-release.ps1 builds it:
;
;   ISCC.exe /DVersion=<x.y.z> /DExe=<s1mp1e.exe> /DNotices=<THIRD-PARTY-NOTICES.txt> /DWorldconv=<worldconv.jar>
;            /DOutDir=<folder> installer\S1mp1e.iss
;
; Per-user install (no UAC), so the launcher's own updater can run the next installer silently and upgrade in place.
; The AppId is the old (Avalonia) launcher's: installing over 0.1.x / 0.2.x replaces it. Its 200+ files are removed by
; its own uninstaller first ([Code]), which knows exactly what it installed; settings, accounts, playtime and the game
; folder are never touched (they are not in the program folder).

#define AppName "S1mp1e"
#define ExeName "S1mp1e.exe"
#ifndef Version
  #error Version is required: /DVersion=x.y.z
#endif
#ifndef Exe
  #error Exe is required: /DExe=<path to s1mp1e.exe>
#endif
#ifndef Notices
  #error Notices is required: /DNotices=<path to THIRD-PARTY-NOTICES.txt>
#endif
#ifndef Worldconv
  #error Worldconv is required: /DWorldconv=<path to worldconv.jar>
#endif
#ifndef OutDir
  #define OutDir "..\target-release\installer"
#endif

[Setup]
; Stable AppId: never change it, or upgrades install side by side instead of over.
AppId={{9E5F1C2A-7B44-4E6E-9A1F-5D9C3B7A1E00}
AppName={#AppName}
AppVersion={#Version}
AppVerName={#AppName} {#Version}
AppPublisher={#AppName}
AppPublisherURL=https://github.com/tien11668899/S1mp1e
AppSupportURL=https://github.com/tien11668899/S1mp1e/issues
AppUpdatesURL=https://github.com/tien11668899/S1mp1e/releases
AppCopyright=Copyright (c) 2026 tien11668899
VersionInfoVersion={#Version}
VersionInfoDescription={#AppName} Setup
DefaultDirName={autopf}\{#AppName}
DisableProgramGroupPage=yes
DisableDirPage=auto
PrivilegesRequired=lowest
PrivilegesRequiredOverridesAllowed=dialog
OutputDir={#OutDir}
OutputBaseFilename=S1mp1e-Setup-{#Version}
SetupIconFile=..\assets\icon.ico
UninstallDisplayIcon={app}\{#ExeName}
UninstallDisplayName={#AppName}
WizardStyle=modern
Compression=lzma2/max
SolidCompression=yes
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
; Windows 10 or later (Direct3D 12 / Vulkan renderer)
MinVersion=10.0
; the updater runs this silently while the launcher is still open: Restart Manager closes it
CloseApplications=yes
RestartApplications=no

[Languages]
; Traditional Chinese wizard and uninstaller (the repository's own translation of Inno's Default.isl)
Name: "zhtw"; MessagesFile: "..\..\installer\ChineseTraditional.isl"

[Tasks]
Name: "desktopicon"; Description: "{cm:CreateDesktopIcon}"; GroupDescription: "{cm:AdditionalIcons}"

[InstallDelete]
; left behind by the old launcher at run time (not by its installer, so its uninstaller keeps it)
Type: files; Name: "{app}\logs\latest.log"
Type: dirifempty; Name: "{app}\logs"

[Files]
Source: "{#Exe}"; DestDir: "{app}"; DestName: "{#ExeName}"; Flags: ignoreversion
; the world converter (世界 → 轉換成其他版本的副本) runs on the installed 26.3's Java and classpath
Source: "{#Worldconv}"; DestDir: "{app}"; DestName: "worldconv.jar"; Flags: ignoreversion
Source: "{#Notices}"; DestDir: "{app}"; DestName: "THIRD-PARTY-NOTICES.txt"; Flags: ignoreversion
Source: "..\..\LICENSE"; DestDir: "{app}"; DestName: "LICENSE.txt"; Flags: ignoreversion

[Icons]
Name: "{autoprograms}\{#AppName}"; Filename: "{app}\{#ExeName}"
Name: "{autodesktop}\{#AppName}"; Filename: "{app}\{#ExeName}"; Tasks: desktopicon

[Run]
; Both start the launcher THROUGH explorer.exe, never as Setup's own child: Setup runs with Redirection Guard (it
; refuses to follow junctions made by non-admin users), a child inherits that, and so would the game the launcher
; starts, which then cannot open the saves / resourcepacks junctions of its folder. (The launcher also restarts itself
; through Explorer when it finds the guard on.)
Filename: "{win}\explorer.exe"; Parameters: """{app}\{#ExeName}"""; Description: "啟動 {#AppName}"; Flags: nowait postinstall skipifsilent
Filename: "{win}\explorer.exe"; Parameters: """{app}\{#ExeName}"""; Flags: nowait skipifnotsilent

[Code]
const
  UninstallKey = 'Software\Microsoft\Windows\CurrentVersion\Uninstall\{9E5F1C2A-7B44-4E6E-9A1F-5D9C3B7A1E00}_is1';
  { the launcher's window class (platform::WINDOW_CLASS in the launcher) }
  LauncherWindowClass = 'S1mp1eLauncherWindow';
  WM_CLOSE = $0010;

{ Ask a running launcher to close, as its own close button does, and wait until it has gone (10 s at most). Setup does
  not need it (Restart Manager closes the launcher), the uninstaller does: it would leave S1mp1e.exe behind. A game the
  launcher started keeps running. }
procedure CloseLauncher();
var
  Waited: Integer;
begin
  if FindWindowByClassName(LauncherWindowClass) = 0 then
    exit;
  Log('Closing the running launcher');
  PostMessage(FindWindowByClassName(LauncherWindowClass), WM_CLOSE, 0, 0);
  Waited := 0;
  while (FindWindowByClassName(LauncherWindowClass) <> 0) and (Waited < 40) do begin
    Sleep(250);
    Waited := Waited + 1;
  end;
  { the window goes first; give the process a moment to let go of its exe }
  Sleep(1000);
end;

function InitializeUninstall(): Boolean;
begin
  CloseLauncher();
  Result := True;
end;

{ "0.2.14" -> the old launcher (major 0, minor below 3) }
function IsOldLauncher(Version: String): Boolean;
var
  Rest: String;
  P, Major, Minor: Integer;
begin
  P := Pos('.', Version);
  if P = 0 then begin
    Result := False;
    exit;
  end;
  Major := StrToIntDef(Copy(Version, 1, P - 1), -1);
  Rest := Copy(Version, P + 1, Length(Version));
  P := Pos('.', Rest);
  if P = 0 then P := Length(Rest) + 1;
  Minor := StrToIntDef(Copy(Rest, 1, P - 1), -1);
  Result := (Major = 0) and (Minor >= 0) and (Minor < 3);
end;

{ The old launcher's uninstaller, when that is what is installed (per user, or for everyone) }
function OldUninstaller(var Command: String): Boolean;
var
  Version: String;
begin
  Result := False;
  if RegQueryStringValue(HKCU, UninstallKey, 'DisplayVersion', Version) and IsOldLauncher(Version) then
    Result := RegQueryStringValue(HKCU, UninstallKey, 'UninstallString', Command)
  else if RegQueryStringValue(HKLM, UninstallKey, 'DisplayVersion', Version) and IsOldLauncher(Version) then
    Result := RegQueryStringValue(HKLM, UninstallKey, 'UninstallString', Command);
  Result := Result and (Command <> '');
end;

{ The old uninstaller is still at work: its uninstall entry or its own exe (the last things it removes) are there }
function OldUninstallRunning(Exe: String): Boolean;
begin
  Result := RegKeyExists(HKCU, UninstallKey) or RegKeyExists(HKLM, UninstallKey) or FileExists(Exe);
end;

procedure CurStepChanged(CurStep: TSetupStep);
var
  Command, Exe: String;
  Code, Waited: Integer;
begin
  { right before files are copied (the running launcher is closed by then): remove the old launcher's files }
  if (CurStep = ssInstall) and OldUninstaller(Command) then begin
    Exe := RemoveQuotes(Command);
    Log('Removing the old launcher first: ' + Command);
    if not Exec(Exe, '/VERYSILENT /SUPPRESSMSGBOXES /NORESTART', '', SW_HIDE, ewWaitUntilTerminated, Code) then
      Log('The old uninstaller did not run (' + SysErrorMessage(Code) + '); its files stay next to the new ones')
    else begin
      { it returns at once and goes on from a copy of itself in TEMP: the new files must not be copied while it is
        still deleting (it would delete the new S1mp1e.exe, which has the old one's name) }
      Waited := 0;
      while OldUninstallRunning(Exe) and (Waited < 240) do begin
        Sleep(250);
        Waited := Waited + 1;
      end;
      if OldUninstallRunning(Exe) then
        Log('The old uninstaller is still running after 60 s; installing anyway')
      else
        Log('The old uninstaller finished (' + IntToStr(Waited * 250) + ' ms after it returned ' + IntToStr(Code) + ')');
    end;
  end;
end;
