; 声屿 安装脚本（Inno Setup 6）——v2.0.4
#define MyAppName "声屿"
#define MyAppVersion "2.0.4"
#define MyAppPublisher "Sound Isle"
#define MyAppExeName "声屿 v2.0.4.exe"
#define SrcDir "D:\声屿\输出\播放器App v2.0.4"

[Setup]
AppId={{6C1F2A94-3D7B-4E58-9A21-5B8E7C0D4F13}
AppName={#MyAppName}
AppVersion={#MyAppVersion}
AppVerName={#MyAppName} {#MyAppVersion}
AppPublisher={#MyAppPublisher}
; 2.0.4：安装目录固定（不再带版本号），新版直接原地覆盖升级
DefaultDirName={localappdata}\Programs\{#MyAppName}
DisableDirPage=no
DefaultGroupName={#MyAppName}
DisableProgramGroupPage=yes
PrivilegesRequired=lowest
PrivilegesRequiredOverridesAllowed=dialog
OutputDir=D:\声屿\输出\安装包
OutputBaseFilename=声屿 v2.0.4-安装包
SetupIconFile={%USERPROFILE%}\musicdl-web\icon.ico
UninstallDisplayIcon={app}\{#MyAppExeName}
Compression=lzma2/max
SolidCompression=yes
WizardStyle=modern
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
CloseApplications=yes
RestartApplications=no
; 不能沿用旧安装目录（旧版都带版本号），数据由下面 [Code] 自己迁移
UsePreviousAppDir=no

[Languages]
Name: "zh"; MessagesFile: "{%USERPROFILE%}\musicdl-web\installer\zh-cn.isl"

[Tasks]
Name: "desktopicon"; Description: "创建桌面快捷方式"; GroupDescription: "附加任务："; Flags: checkedonce

[Files]
Source: "{#SrcDir}\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs
Source: "{%USERPROFILE%}\musicdl-web\使用说明.txt"; DestDir: "{app}"; Flags: ignoreversion

[Icons]
Name: "{autoprograms}\{#MyAppName} {#MyAppVersion}"; Filename: "{app}\{#MyAppExeName}"
Name: "{autodesktop}\{#MyAppName} v{#MyAppVersion}"; Filename: "{app}\{#MyAppExeName}"; Tasks: desktopicon

[Run]
Filename: "{app}\{#MyAppExeName}"; Description: "立即启动 {#MyAppName}"; Flags: nowait postinstall skipifsilent

[UninstallDelete]
Type: filesandordirs; Name: "{app}\downloads"
Type: filesandordirs; Name: "{app}\musicdl_outputs"
Type: filesandordirs; Name: "{app}\.webview"

[Code]
{ ------------------------------------------------------------------
  2.0.4 自动接管旧版本：
    1) 结束正在运行的旧程序
    2) 把旧安装目录里的 .webview 数据（收藏 / 关注 / 主题）搬到新目录
    3) 静默卸载所有历史「声屿 v*」目录，残留一并删除
    4) 删掉旧版本的桌面 / 开始菜单快捷方式，只留当前版本
  ------------------------------------------------------------------ }

procedure KillRunning;
var
  Code: Integer;
begin
  Exec('taskkill', '/F /IM "声屿 v*.exe" /T', '', SW_HIDE, ewWaitUntilTerminated, Code);
  Exec('taskkill', '/F /IM "声屿.exe" /T', '', SW_HIDE, ewWaitUntilTerminated, Code);
end;

procedure MigrateUserData(OldDir, NewDir: String);
var
  Code: Integer;
begin
  if not DirExists(OldDir + '\.webview') then
    exit;
  { 新目录已经有数据就不覆盖，避免把新装的收藏冲掉 }
  if DirExists(NewDir + '\.webview') then
    exit;
  ForceDirectories(NewDir);
  Exec(ExpandConstant('{cmd}'),
       '/c xcopy /E /I /H /Y "' + OldDir + '\.webview" "' + NewDir + '\.webview" >nul 2>nul',
       '', SW_HIDE, ewWaitUntilTerminated, Code);
end;

procedure CleanOldInstalls;
var
  FindRec: TFindRec;
  Root, NewDir, P, Unins: String;
  Code: Integer;
  Dirs: TStringList;
  i: Integer;
begin
  Root := ExpandConstant('{localappdata}\Programs');
  NewDir := ExpandConstant('{app}');
  Dirs := TStringList.Create;
  try
    if FindFirst(Root + '\声屿*', FindRec) then
    begin
      try
        repeat
          if (FindRec.Attributes and FILE_ATTRIBUTE_DIRECTORY) <> 0 then
          begin
            P := Root + '\' + FindRec.Name;
            if CompareText(P, NewDir) <> 0 then
              Dirs.Add(P);
          end;
        until not FindNext(FindRec);
      finally
        FindClose(FindRec);
      end;
    end;

    for i := 0 to Dirs.Count - 1 do
    begin
      P := Dirs.Strings[i];
      MigrateUserData(P, NewDir);
      Unins := P + '\unins000.exe';
      if FileExists(Unins) then
        Exec(Unins, '/VERYSILENT /SUPPRESSMSGBOXES /NORESTART', '', SW_HIDE, ewWaitUntilTerminated, Code);
      if DirExists(P) then
        DelTree(P, True, True, True);
    end;
  finally
    Dirs.Free;
  end;
end;

procedure RemoveOldShortcuts;
var
  FindRec: TFindRec;
  Dir: String;
begin
  { 桌面和开始菜单里所有「声屿」快捷方式先清掉（含旧版带版本号的），
    当前版本由 [Icons] 在安装时重新创建 }
  Dir := ExpandConstant('{userdesktop}');
  if FindFirst(Dir + '\声屿*.lnk', FindRec) then
  begin
    try
      repeat
        DeleteFile(Dir + '\' + FindRec.Name);
      until not FindNext(FindRec);
    finally
      FindClose(FindRec);
    end;
  end;

  Dir := ExpandConstant('{userprograms}');
  if FindFirst(Dir + '\声屿*.lnk', FindRec) then
  begin
    try
      repeat
        DeleteFile(Dir + '\' + FindRec.Name);
      until not FindNext(FindRec);
    finally
      FindClose(FindRec);
    end;
  end;
end;

procedure CleanOldExesInAppDir;
var
  FindRec: TFindRec;
  Dir, Cur: String;
begin
  { 原地升级时，同目录里上一次版本的 声屿 vX.exe 不会被覆盖掉，留着就成两个程序，清掉 }
  Dir := ExpandConstant('{app}');
  if not DirExists(Dir) then
    exit;
  Cur := '{#MyAppExeName}';
  if FindFirst(Dir + '\声屿*.exe', FindRec) then
  begin
    try
      repeat
        if CompareText(FindRec.Name, Cur) <> 0 then
          DeleteFile(Dir + '\' + FindRec.Name);
      until not FindNext(FindRec);
    finally
      FindClose(FindRec);
    end;
  end;
end;

procedure CurStepChanged(CurStep: TSetupStep);
begin
  if CurStep = ssInstall then
  begin
    KillRunning;
    ForceDirectories(ExpandConstant('{app}'));
    CleanOldExesInAppDir;
    CleanOldInstalls;
    RemoveOldShortcuts;
  end;
end;