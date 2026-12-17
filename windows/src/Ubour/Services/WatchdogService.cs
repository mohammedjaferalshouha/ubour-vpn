using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Text;

namespace Ubour.Services;

public static class WatchdogService
{
    private static Process? _watchdogProcess;

    public static void StartWatchdog(params Process?[] managedProcesses)
    {
        StopWatchdog();

        try
        {
            var identities = new List<(int ProcessId, long StartTicks, string ExecutablePath)>();
            foreach (var process in managedProcesses)
            {
                try
                {
                    if (process == null || process.HasExited) continue;
                    string? path = GoodbyeDpiManager.TryGetProcessImagePath(process);
                    if (string.IsNullOrWhiteSpace(path) && !string.IsNullOrWhiteSpace(process.StartInfo.FileName))
                    {
                        path = Path.GetFullPath(process.StartInfo.FileName);
                    }
                    if (string.IsNullOrWhiteSpace(path)) continue;

                    long startedAt = process.StartTime.ToUniversalTime().Ticks;
                    identities.Add((process.Id, startedAt, path));
                }
                catch { }
            }

            if (identities.Count == 0) return;

            bool stopWinDivert = identities.Any(id =>
                string.Equals(Path.GetFileName(id.ExecutablePath), "goodbyedpi.exe", StringComparison.OrdinalIgnoreCase));

            string script = BuildWatchdogScript(Environment.ProcessId, identities, stopWinDivert);
            string encoded = Convert.ToBase64String(Encoding.Unicode.GetBytes(script));

            _watchdogProcess = Process.Start(new ProcessStartInfo
            {
                FileName = ResolvePowerShellExecutable(),
                Arguments = $"-NoProfile -NonInteractive -WindowStyle Hidden -EncodedCommand {encoded}",
                CreateNoWindow = true,
                UseShellExecute = false,
                WindowStyle = ProcessWindowStyle.Hidden
            });
            if (_watchdogProcess != null) AppLogger.Info($"[Watchdog] Recovery guard started for {identities.Count} app-owned process(es).");
        }
        catch (Exception ex)
        {
            AppLogger.Warn($"[Watchdog] Failed to start recovery guard: {ex.Message}");
        }
    }

    private static string ResolvePowerShellExecutable()
    {
        if (Environment.Is64BitOperatingSystem && !Environment.Is64BitProcess)
        {
            string sysnativePs = Path.Combine(
                Environment.GetFolderPath(Environment.SpecialFolder.Windows),
                "Sysnative",
                "WindowsPowerShell",
                "v1.0",
                "powershell.exe");
            if (File.Exists(sysnativePs)) return sysnativePs;
        }
        return "powershell.exe";
    }

    internal static string BuildWatchdogScript(
        int parentPid,
        IReadOnlyList<(int ProcessId, long StartTicks, string ExecutablePath)> identities,
        bool stopWinDivert)
    {
        var entries = identities.Select(identity =>
        {
            string escapedPath = identity.ExecutablePath.Replace("'", "''", StringComparison.Ordinal);
            return $"@{{ Id={identity.ProcessId}; StartTicks={identity.StartTicks}; Path='{escapedPath}' }}";
        });

        var sb = new StringBuilder();
        sb.Append("$ErrorActionPreference='SilentlyContinue'; ");
        sb.Append($"Wait-Process -Id {parentPid}; ");
        sb.Append($"foreach ($identity in @({string.Join(",", entries)})) {{ ");
        sb.Append("$owned=Get-Process -Id $identity.Id; ");
        sb.Append("$ownedPath=$owned.Path; ");
        sb.Append("if (-not $ownedPath) { $ownedPath=(Get-CimInstance Win32_Process -Filter ('ProcessId=' + $identity.Id)).ExecutablePath }; ");
        sb.Append("if ($owned -and $ownedPath -ieq $identity.Path -and [math]::Abs($owned.StartTime.ToUniversalTime().Ticks - $identity.StartTicks) -lt 10000000) { ");
        sb.Append("Stop-Process -Id $identity.Id -Force -ErrorAction SilentlyContinue; ");
        sb.Append("Wait-Process -Id $identity.Id -Timeout 5 -ErrorAction SilentlyContinue } }");

        if (stopWinDivert)
        {
            sb.Append("; foreach ($svc in @('WinDivert','WinDivert1.4','WinDivert14')) { ");
            sb.Append("& sc.exe stop $svc | Out-Null; ");
            sb.Append("for ($i = 0; $i -lt 40; $i++) { ");
            sb.Append("$q = (& sc.exe query $svc 2>&1 | Out-String); ");
            sb.Append("if ($LASTEXITCODE -eq 1060 -or $q -match 'STOPPED') { break }; ");
            sb.Append("Start-Sleep -Milliseconds 100 }; ");
            sb.Append("& sc.exe delete $svc | Out-Null }");
        }

        // Restore Windows system proxy and DNS snapshots if the app was force-terminated before normal cleanup.
        sb.Append("; $stateDir=Join-Path ([Environment]::GetFolderPath('LocalApplicationData')) 'Ubour\\system-state'; ");
        sb.Append("$proxyFile=Join-Path $stateDir 'proxy.json'; ");
        sb.Append("if (Test-Path $proxyFile) { try { ");
        sb.Append("$psnap=Get-Content -LiteralPath $proxyFile -Raw | ConvertFrom-Json; ");
        sb.Append("$regPath='HKCU:\\Software\\Microsoft\\Windows\\CurrentVersion\\Internet Settings'; ");
        sb.Append("$cur=Get-ItemProperty -LiteralPath $regPath -ErrorAction SilentlyContinue; ");
        sb.Append("if ($cur -and [int]$cur.ProxyEnable -eq 1 -and ([string]$cur.ProxyServer -ieq [string]$psnap.AppliedServer)) { ");
        sb.Append("function Restore-RegVal($name,$v) { ");
        sb.Append("if (-not $v -or -not $v.Exists) { Remove-ItemProperty -LiteralPath $regPath -Name $name -ErrorAction SilentlyContinue; return }; ");
        sb.Append("$k=[Microsoft.Win32.RegistryValueKind]([int]$v.Kind); ");
        sb.Append("$val=switch ([int]$v.Kind) { 4 { [int]$v.Value } 11 { [long]$v.Value } 3 { [Convert]::FromBase64String([string]$v.Value) } 7 { [string[]](([string]$v.Value) -split \"`n\") } default { if ($null -ne $v.Value) { [string]$v.Value } else { '' } } }; ");
        sb.Append("[Microsoft.Win32.Registry]::SetValue('HKEY_CURRENT_USER\\Software\\Microsoft\\Windows\\CurrentVersion\\Internet Settings',$name,$val,$k) }; ");
        sb.Append("Restore-RegVal 'ProxyEnable' $psnap.ProxyEnable; Restore-RegVal 'ProxyServer' $psnap.ProxyServer; ");
        sb.Append("Add-Type -MemberDefinition '[DllImport(\"wininet.dll\")] public static extern bool InternetSetOption(IntPtr h,int o,IntPtr b,int l);' -Name 'WinInetN' -Namespace 'UbourWd' -ErrorAction SilentlyContinue; ");
        sb.Append("[UbourWd.WinInetN]::InternetSetOption([IntPtr]::Zero,39,[IntPtr]::Zero,0) | Out-Null; ");
        sb.Append("[UbourWd.WinInetN]::InternetSetOption([IntPtr]::Zero,37,[IntPtr]::Zero,0) | Out-Null }; ");
        sb.Append("Remove-Item -LiteralPath $proxyFile -Force -ErrorAction SilentlyContinue } catch {} }; ");
        sb.Append("$dnsFile=Join-Path $stateDir 'dns.json'; ");
        sb.Append("if (Test-Path $dnsFile) { try { ");
        sb.Append("$snaps=@(Get-Content -LiteralPath $dnsFile -Raw | ConvertFrom-Json); $failed=@(); ");
        sb.Append("function Restore-Fam($alias,$fam,$srvs,$dhcp) { ");
        sb.Append("if ($dhcp) { & netsh.exe interface $fam set dnsservers name=\"$alias\" source=dhcp | Out-Null; return ($LASTEXITCODE -eq 0) }; ");
        sb.Append("$arr=@($srvs | Where-Object { -not [string]::IsNullOrWhiteSpace($_) }); ");
        sb.Append("if ($arr.Count -eq 0) { & netsh.exe interface $fam set dnsservers name=\"$alias\" source=static address=none validate=no | Out-Null; return ($LASTEXITCODE -eq 0) }; ");
        sb.Append("& netsh.exe interface $fam set dnsservers name=\"$alias\" source=static address=\"$($arr[0])\" validate=no | Out-Null; ");
        sb.Append("if ($LASTEXITCODE -ne 0) { return $false }; ");
        sb.Append("for ($idx=1; $idx -lt $arr.Count; $idx++) { & netsh.exe interface $fam add dnsservers name=\"$alias\" address=\"$($arr[$idx])\" index=$($idx+1) validate=no | Out-Null; if ($LASTEXITCODE -ne 0) { return $false } }; ");
        sb.Append("return $true }; ");
        sb.Append("foreach ($s in $snaps) { if (-not $s -or [string]::IsNullOrWhiteSpace($s.Alias)) { continue }; ");
        sb.Append("$r4=Restore-Fam ([string]$s.Alias) 'ipv4' $s.V4 ([bool]$s.V4Dhcp); $r6=Restore-Fam ([string]$s.Alias) 'ipv6' $s.V6 ([bool]$s.V6Dhcp); ");
        sb.Append("if (-not ($r4 -and $r6)) { $failed+=$s } }; ");
        sb.Append("if ($failed.Count -eq 0) { Remove-Item -LiteralPath $dnsFile -Force -ErrorAction SilentlyContinue } else { ConvertTo-Json -InputObject @($failed) -Compress | Set-Content -LiteralPath $dnsFile -Encoding UTF8 }; ");
        sb.Append("& ipconfig.exe /flushdns | Out-Null } catch {} }");

        return sb.ToString();
    }

    public static void StopWatchdog()
    {
        try
        {
            if (_watchdogProcess != null && !_watchdogProcess.HasExited)
                _watchdogProcess.Kill(true);
        }
        catch { }
        finally
        {
            _watchdogProcess?.Dispose();
            _watchdogProcess = null;
        }
    }
}
