; Installs for the current user only, so no administrator password is needed.
#ifndef Version
  #define Version "0.0.0"
#endif
#define Exe "CleanTorrent.exe"

[Setup]
AppId={{6F0B2C0E-6E0B-4C57-9C93-3B1C6E1D7A42}
AppName=Clean Torrent
AppVersion={#Version}
AppPublisher=Clean Torrent
DefaultDirName={autopf}\Clean Torrent
DisableProgramGroupPage=yes
DisableDirPage=yes
PrivilegesRequired=lowest
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
MinVersion=10.0.17763
OutputDir=..\dist
OutputBaseFilename=CleanTorrent-Setup
SetupIconFile=..\build\icon.ico
UninstallDisplayIcon={app}\{#Exe}
WizardStyle=modern
Compression=lzma2/max
SolidCompression=yes
CloseApplications=force
RestartApplications=no
ChangesAssociations=yes

[Tasks]
Name: desktop; Description: "Put a shortcut on the desktop"
Name: links; Description: "Open magnet links and .torrent files with Clean Torrent"

[InstallDelete]
Type: filesandordirs; Name: "{app}\_internal"

[Files]
Source: "..\dist\CleanTorrent\*"; DestDir: "{app}"; Flags: recursesubdirs ignoreversion

[Icons]
Name: "{autoprograms}\Clean Torrent"; Filename: "{app}\{#Exe}"
Name: "{autodesktop}\Clean Torrent"; Filename: "{app}\{#Exe}"; Tasks: desktop

[Registry]
Root: HKCU; Subkey: "Software\Classes\CleanTorrent.File"; ValueType: string; ValueData: "Torrent file"; Flags: uninsdeletekey; Tasks: links
Root: HKCU; Subkey: "Software\Classes\CleanTorrent.File\DefaultIcon"; ValueType: string; ValueData: "{app}\{#Exe},0"; Tasks: links
Root: HKCU; Subkey: "Software\Classes\CleanTorrent.File\shell\open\command"; ValueType: string; ValueData: """{app}\{#Exe}"" ""%1"""; Tasks: links
Root: HKCU; Subkey: "Software\Classes\.torrent"; ValueType: string; ValueData: "CleanTorrent.File"; Flags: uninsdeletevalue; Tasks: links
Root: HKCU; Subkey: "Software\Classes\.torrent\OpenWithProgids"; ValueType: string; ValueName: "CleanTorrent.File"; Flags: uninsdeletevalue; Tasks: links
Root: HKCU; Subkey: "Software\Classes\magnet"; ValueType: string; ValueData: "URL:Magnet link"; Flags: uninsdeletekey; Tasks: links
Root: HKCU; Subkey: "Software\Classes\magnet"; ValueType: string; ValueName: "URL Protocol"; ValueData: ""; Tasks: links
Root: HKCU; Subkey: "Software\Classes\magnet\shell\open\command"; ValueType: string; ValueData: """{app}\{#Exe}"" ""%1"""; Tasks: links

[Run]
Filename: "{app}\{#Exe}"; Description: "Open Clean Torrent"; Flags: nowait postinstall skipifsilent

[UninstallRun]
Filename: "{sys}\taskkill.exe"; Parameters: "/f /im {#Exe}"; Flags: runhidden; RunOnceId: "StopApp"
