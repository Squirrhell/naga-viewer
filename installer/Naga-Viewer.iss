#define AppName "Naga-Viewer"
#define AppVersion "1.0.0"
#define AppPublisher "Naga-Viewer"

[Setup]
AppId={{5F0A9AC8-6D7A-4E5B-BF0C-9C9F1A6584D2}
AppName={#AppName}
AppVersion={#AppVersion}
AppPublisher={#AppPublisher}
DefaultDirName={localappdata}\Programs\Naga-Viewer
DefaultGroupName=Naga-Viewer
UninstallDisplayName=Naga-Viewer
UninstallDisplayIcon={app}\Naga-Viewer.Server.exe
OutputDir=..\dist
OutputBaseFilename=Naga-Viewer-Setup-win-x64
SetupIconFile=..\server\Resources\Naga-Viewer.ico
VersionInfoVersion=1.0.0.0
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
PrivilegesRequired=lowest
WizardStyle=modern
DisableProgramGroupPage=yes
CloseApplications=yes
Compression=lzma2
SolidCompression=yes

[Tasks]
Name: "desktopicon"; Description: "Créer une icône sur le Bureau"; GroupDescription: "Raccourcis supplémentaires :"; Flags: unchecked

[Files]
Source: "..\server\publish\win-x64\*"; DestDir: "{app}"; Excludes: "*.pdb"; Flags: ignoreversion recursesubdirs createallsubdirs

[Icons]
Name: "{autoprograms}\Naga-Viewer"; Filename: "{app}\Naga-Viewer.Server.exe"; WorkingDir: "{app}"
Name: "{autodesktop}\Naga-Viewer"; Filename: "{app}\Naga-Viewer.Server.exe"; WorkingDir: "{app}"; Tasks: desktopicon

[Run]
Filename: "{app}\Naga-Viewer.Server.exe"; Description: "Lancer Naga-Viewer"; Flags: postinstall nowait skipifsilent

[Code]
procedure CurUninstallStepChanged(CurUninstallStep: TUninstallStep);
begin
  if CurUninstallStep = usUninstall then
    RegDeleteValue(HKEY_CURRENT_USER, 'Software\Microsoft\Windows\CurrentVersion\Run', 'Naga-Viewer');
end;
