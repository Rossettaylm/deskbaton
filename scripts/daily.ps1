param(
    [Parameter(Mandatory)][ValidateSet('Status','Prepare','Restore','Apply','Close','Prune')][string]$Action,
    [ValidatePattern('^[a-f0-9]{64}$')][string]$Source,
    [ValidatePattern('^[a-f0-9]{64}$')][string]$Target,
    [int]$PanelId
)
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
$entries = @(Get-ItemProperty 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Uninstall\*' |
    Where-Object DisplayName -eq 'DeskBaton')
if ($entries.Count -ne 1) { throw '需要唯一的当前用户 DeskBaton 安装' }
$install = (Get-Item -LiteralPath $entries[0].InstallLocation.Trim('"')).FullName
$names = @('deskbaton-gui.exe','deskbaton.exe')
$exe = Join-Path $install $names[0]
$identity = [Security.Principal.WindowsIdentity]::GetCurrent()

function Get-VersionId([string]$Dir) {
    $hashes = foreach ($name in $names) {
        $item = Get-Item -LiteralPath (Join-Path $Dir $name)
        if ($item.Attributes -band [IO.FileAttributes]::ReparsePoint) { throw '禁止替换链接' }
        (Get-FileHash -LiteralPath $item.FullName).Hash.ToLowerInvariant()
    }
    $sha = [Security.Cryptography.SHA256]::Create()
    try {
        $bytes = $sha.ComputeHash([Text.Encoding]::ASCII.GetBytes(($hashes -join '')))
        [BitConverter]::ToString($bytes).Replace('-','').ToLowerInvariant()
    } finally { $sha.Dispose() }
}

function Get-Panel {
    $panels = @(Get-Process -Name deskbaton-gui -ErrorAction SilentlyContinue |
        Where-Object { $_.Path -eq $exe })
    if (!$panels.Count) { return }
    $panel = $panels[0]
    if ($panels.Count -ne 1 -or !$panel.SessionId -or
        !(Get-Process explorer | Where-Object SessionId -eq $panel.SessionId)) {
        throw '安装版进程与登录桌面不匹配'
    }
    $info = Get-CimInstance Win32_Process -Filter "ProcessId=$($panel.Id)"
    if ($info.CommandLine -match '(?:^|\s)--lab\b' -or
        (Invoke-CimMethod $info -MethodName GetOwnerSid).Sid -ne $identity.User.Value) {
        throw '不能操作测试实例或其他用户进程'
    }
    $panel
}

if ($Action -eq 'Close') {
    $panel = Get-Panel
    if (!$panel -or $panel.Id -ne $PanelId) { throw '待退出进程已改变' }
    # 托盘面板通常不可见，CloseMainWindow 找不到它。
    Add-Type -Name PanelWindow -Namespace DeskBaton -MemberDefinition @'
[System.Runtime.InteropServices.DllImport("user32.dll", CharSet=System.Runtime.InteropServices.CharSet.Unicode)]
public static extern System.IntPtr FindWindowEx(System.IntPtr parent, System.IntPtr after, System.IntPtr cls, string title);
[System.Runtime.InteropServices.DllImport("user32.dll")]
public static extern uint GetWindowThreadProcessId(System.IntPtr h, out uint process);
[System.Runtime.InteropServices.DllImport("user32.dll")]
public static extern bool PostMessage(System.IntPtr h, uint msg, System.IntPtr w, System.IntPtr l);
'@
    $zero = [IntPtr]::Zero
    $window = $zero
    do {
        $window = [DeskBaton.PanelWindow]::FindWindowEx($zero,$window,$zero,'DeskBaton')
        if ($window -eq $zero) { throw '未找到日常面板窗口' }
        [uint32]$owner = 0
        [DeskBaton.PanelWindow]::GetWindowThreadProcessId($window,[ref]$owner) | Out-Null
    } while ($owner -ne $panel.Id)
    if (![DeskBaton.PanelWindow]::PostMessage($window,0x0010,$zero,$zero)) { throw '无法投递 WM_CLOSE' }
    return
}

function Get-State {
    $panel = Get-Panel
    if (!$panel) { throw '未检测到 Windows 日常面板' }
    $cli = Join-Path $install $names[1]
    $devices = & $cli devices --json
    if ($LASTEXITCODE -ne 0) { throw '无法查询配对状态' }
    $peers = foreach ($peer in ($devices | ConvertFrom-Json)) {
        @{fingerprint=$peer.fingerprint; online=$peer.online}
    }
    @{id=Get-VersionId $install; pid=$panel.Id; session=$panel.SessionId; peers=@($peers | Where-Object { $_ })}
}

function Save-Version([string]$Dir, [switch]$Build) {
    $id = Get-VersionId $Dir
    $dest = Join-Path $PSScriptRoot $id
    if (!(Test-Path -LiteralPath $dest)) {
        $temp = New-Item -ItemType Directory -Path (Join-Path $PSScriptRoot ([guid]::NewGuid().ToString('N')))
        foreach ($name in $names) { Copy-Item -LiteralPath (Join-Path $Dir $name) -Destination $temp.FullName }
        if ((Get-VersionId $temp.FullName) -ne $id) { throw '程序备份校验失败' }
        if ($Build) { New-Item -ItemType File -Path (Join-Path $temp.FullName '.dev-build') | Out-Null }
        Move-Item -LiteralPath $temp.FullName -Destination $dest
    }
    if ((Get-VersionId $dest) -ne $id) { throw '已有快照校验失败' }
    $id
}

function Import-Version {
    $archive = Join-Path $PSScriptRoot "$Source.tar"
    if ((Get-FileHash -LiteralPath $archive).Hash -ne $Source) { throw '上传包摘要不一致' }
    $temp = New-Item -ItemType Directory -Path (Join-Path $PSScriptRoot ([guid]::NewGuid().ToString('N')))
    try {
        & tar.exe -xf $archive -C $temp.FullName @names
        if ($LASTEXITCODE -ne 0) { throw '解包失败' }
        Save-Version $temp.FullName -Build
    } finally {
        Remove-Item -LiteralPath $archive
        Remove-Item -LiteralPath $temp.FullName -Recurse
    }
}

# SSH 位于 Session 0。退出请求和新进程都必须在当前用户的登录会话执行。
function Invoke-Desktop([int]$PanelId = 0) {
    $Program = $exe
    $Arguments = $null
    if ($PanelId) {
        $Program = Join-Path $PSHOME 'powershell.exe'
        $Arguments = '-NoProfile -NonInteractive -WindowStyle Hidden -File "' + $PSCommandPath + '" -Action Close -PanelId ' + $PanelId
    }
    $task = 'DeskBaton-Daily-' + [guid]::NewGuid().ToString('N')
    $params = @{Execute=$Program; WorkingDirectory=$install}
    if ($Arguments) { $params.Argument = $Arguments }
    $launch = New-ScheduledTaskAction @params
    $user = New-ScheduledTaskPrincipal -UserId $identity.Name -LogonType Interactive -RunLevel Limited
    $settings = New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -ExecutionTimeLimit ([TimeSpan]::Zero)
    Register-ScheduledTask -TaskName $task -Action $launch -Principal $user -Settings $settings | Out-Null
    try {
        Start-ScheduledTask -TaskName $task
        for ($i = 0; $i -lt 40; $i++) {
            Start-Sleep -Milliseconds 250
            if ($Arguments) {
                if (!(Get-Process -Id $PanelId -ErrorAction SilentlyContinue)) { return }
            } elseif (Get-Panel) { return }
        }
        $result = (Get-ScheduledTaskInfo -TaskName $task).LastTaskResult
        throw "桌面进程未完成启动或退出 $Program，任务结果 $result"
    } finally { Unregister-ScheduledTask -TaskName $task -Confirm:$false }
}

function Set-Version {
    $current = Get-VersionId $install
    $dir = Join-Path $PSScriptRoot $Target
    if ((Get-VersionId $dir) -ne $Target) { throw '待安装快照已改变' }
    $panel = Get-Panel
    if ($current -eq $Target -and $panel) { return }
    if ($current -notin @($Source,$Target)) {
        # 上次断电可能只替换了一个文件。只允许恢复两份已知快照的组合。
        foreach ($name in $names) {
            $allowed = foreach ($v in @($Source,$Target)) {
                (Get-FileHash -LiteralPath (Join-Path $PSScriptRoot "$v\$name")).Hash
            }
            if ((Get-FileHash -LiteralPath (Join-Path $install $name)).Hash -notin $allowed) {
                throw '安装已被外部更新，停止覆盖'
            }
        }
    }
    $stage = New-Item -ItemType Directory -Path (Join-Path $install ([guid]::NewGuid().ToString('N')))
    try {
        foreach ($name in $names) { Copy-Item -LiteralPath (Join-Path $dir $name) -Destination $stage.FullName }
        if ((Get-VersionId $stage.FullName) -ne $Target) { throw '暂存校验失败' }
        if ($panel) {
            Invoke-Desktop $panel.Id
            if (!$panel.WaitForExit(5000)) { throw '原面板未退出' }
        }
        foreach ($name in $names) {
            [IO.File]::Replace((Join-Path $stage.FullName $name),(Join-Path $install $name),(Join-Path $stage.FullName "$name.old"))
        }
        Invoke-Desktop
    } finally { Remove-Item -LiteralPath $stage.FullName -Recurse }
}

$lock = [IO.File]::Open((Join-Path $PSScriptRoot 'daily.lock'),'OpenOrCreate','ReadWrite','None')
try {
    $result = switch ($Action) {
        'Status' { Get-State }
        'Prune' {
            if (!$Source -or !$Target -or (Get-VersionId $install) -ne $Target) { throw '安装已改变' }
            foreach ($dir in Get-ChildItem -LiteralPath $PSScriptRoot -Directory) {
                if ($dir.Name -notmatch '^[0-9a-f]{64}$' -or $dir.Name -in @($Source,$Target) -or
                    ($dir.Attributes -band [IO.FileAttributes]::ReparsePoint)) { continue }
                $marker = Join-Path $dir.FullName '.dev-build'
                if ((Test-Path -LiteralPath $marker) -and (Get-VersionId $dir.FullName) -eq $dir.Name) {
                    foreach ($name in $names) { Remove-Item -LiteralPath (Join-Path $dir.FullName $name) }
                    Remove-Item -LiteralPath $marker -Force
                    [IO.Directory]::Delete($dir.FullName)
                }
            }
            @{pruned=$true}
        }
        'Apply' {
            if (!$Source -or !$Target) { throw '需要原版本和目标版本' }
            Set-Version
            @{applied=$true}
        }
        default {
            if (!$Source) { throw '需要版本摘要' }
            $state = Get-State
            if ((Save-Version $install) -ne $state.id) { throw '安装已改变' }
            if ($Action -eq 'Prepare') { $next = Import-Version } else { $next = $Source }
            if ((Get-VersionId (Join-Path $PSScriptRoot $next)) -ne $next) { throw '目标快照校验失败' }
            @{current=$state;target=$next}
        }
    }
    ConvertTo-Json -InputObject $result -Depth 5 -Compress
} finally { $lock.Dispose() }
