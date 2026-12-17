using System.ComponentModel;
using System;
using System.Diagnostics;
using System.IO;
using System.Security.Principal;
using System.Threading;
using System.Threading.Tasks;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Threading;
using Ubour.Models;
using Ubour.Services;

using Color = System.Windows.Media.Color;
using ColorConverter = System.Windows.Media.ColorConverter;
using Brush = System.Windows.Media.Brush;
using MessageBox = System.Windows.MessageBox;
using Clipboard = System.Windows.Clipboard;
using Application = System.Windows.Application;
using FlowDirection = System.Windows.FlowDirection;

namespace Ubour.Views;

public partial class MainWindow : Window
{
    private readonly AppSettings _settings;
    private readonly GoodbyeDpiManager _goodbyeDpi = new();
    private readonly SingboxManager _singbox = new();
    private readonly UsqueManager _usque = new();
    private readonly AdBlockEngine _adBlock = new();
    private System.Windows.Forms.NotifyIcon? _notifyIcon;

    private VpnState _currentState = VpnState.DISCONNECTED;
    private DispatcherTimer? _statsTimer;
    private DateTime _connectedTime;
    private string _baseDir = AppDomain.CurrentDomain.BaseDirectory;
    private int _isExiting;
    private WarpLocationInfo? _activeWarpLocation;
    private string _activeWarpProtocolLabel = "";
    private bool _activeWarpIsMasque;
    private bool _activeWarpMasqueHttp2;
    private string _activeWarpEndpointHost = "";
    private int _activeWarpEndpointPort;
    private long _activeWarpLatencyMs;
    private bool _isOptimizingWarp;
    private bool _isSwitchingWarp;
    private bool _isReconnectingWarp;
    private bool _suppressEndpointSelectionChanged;
    private CancellationTokenSource? _warpOptimizeCts;
    private CancellationTokenSource? _warpMonitorCts;
    private DateTime _lastWarpLiveSwitchUtc = DateTime.MinValue;
    private static readonly TimeSpan WarpLiveSwitchCooldown = TimeSpan.FromSeconds(20);
    private string? _lastWarpEndpointStatusKey;
    private WarpPathCandidate? _lastWarpEndpointStatusCandidate;
    private string? _lastWarpEndpointStatusColor;

    private readonly System.Collections.Generic.Queue<string> _pendingUiLogLines = new();
    private readonly object _uiLogLock = new();
    private DispatcherTimer? _uiLogFlushTimer;
    private const int MaxUiLogChars = 120_000;

    private const double DefaultWindowHeight = 678;

    public MainWindow()
    {
        InitializeComponent();
        ApplyWorkAreaBounds(recenter: true);
        Loaded += (_, _) => ApplyWorkAreaBounds(recenter: false);
        _settings = AppSettings.Load();

        DetectBaseDirectory();
        App.RegisterSessionManagers(_goodbyeDpi, _singbox, _adBlock, _usque);

        Task.Run(() => AdBlockEngine.Initialize(_baseDir));

        SetupTrayIcon();
        ApplyLanguage(_settings.Language);
        ApplyTheme(_settings.Theme);
        SetSelectedModeUI(_settings.SelectedMode);
        InitializeEndpointsUI();

        SetupStatsTimer();
        SetupLogsListener();
    }

    private void ApplyWorkAreaBounds(bool recenter = false)
    {
        var workArea = SystemParameters.WorkArea;
        if (workArea.Height <= 0 || workArea.Width <= 0) return;

        double maxAllowedHeight = Math.Max(480, workArea.Height - 8);
        MaxHeight = maxAllowedHeight;
        Height = Math.Min(DefaultWindowHeight, maxAllowedHeight);

        if (recenter || double.IsNaN(Top) || double.IsNaN(Left))
        {
            Left = workArea.Left + Math.Max(0, (workArea.Width - Width) / 2.0);
            Top = workArea.Top + Math.Max(0, (workArea.Height - Height) / 2.0);
            return;
        }

        bool onPrimaryHorizontal = Left >= workArea.Left - Width && Left <= workArea.Right;
        if (onPrimaryHorizontal)
        {
            if (Top < workArea.Top) Top = workArea.Top;
            if (Top + Height > workArea.Bottom) Top = Math.Max(workArea.Top, workArea.Bottom - Height);
        }
    }

    private void DetectBaseDirectory()
    {
        string current = AppDomain.CurrentDomain.BaseDirectory;
        if (Directory.Exists(Path.Combine(current, "engine")))
        {
            _baseDir = current;
            return;
        }

        string archPkg = Environment.Is64BitOperatingSystem ? "Ubour-windows-x64" : "Ubour-windows-x86";
        var dir = new DirectoryInfo(current);
        while (dir != null)
        {
            foreach (string candidate in new[]
            {
                Path.Combine(dir.FullName, archPkg),
                Path.Combine(dir.FullName, "windows", archPkg),
                Path.Combine(dir.FullName, "publish", archPkg)
            })
            {
                if (Directory.Exists(Path.Combine(candidate, "engine")))
                {
                    _baseDir = candidate;
                    return;
                }
            }
            dir = dir.Parent;
        }
    }

    private void SetupStatsTimer()
    {
        _statsTimer = new DispatcherTimer { Interval = TimeSpan.FromSeconds(1) };
        _statsTimer.Tick += (s, e) =>
        {
            if (_currentState == VpnState.CONNECTED)
            {
                var elapsed = DateTime.UtcNow - _connectedTime;
                TxtStatDuration.Text = elapsed.ToString(@"hh\:mm\:ss");
                TxtStatAds.Text = AdBlockEngine.BlockedAdsCount.ToString();
                TxtStatTrackers.Text = AdBlockEngine.BlockedTrackersCount.ToString();
            }
        };
    }

    private void ApplyLanguage(string lang)
    {
        _settings.Language = lang;
        _settings.Save();

        RootGrid.FlowDirection = lang == "ar" ? FlowDirection.RightToLeft : FlowDirection.LeftToRight;
        TxtLangShort.Text = lang == "ar" ? "EN" : "عربي";

        TxtAppTitle.Text = LocalizationManager.Get("AppName", lang);

        TxtModeWarpTitle.Text = LocalizationManager.Get("ModeWarp", lang);
        TxtModeWarpDesc.Text = _settings.WarpEnableAdBlock
            ? LocalizationManager.Get("ModeWarpDescWithAds", lang)
            : LocalizationManager.Get("ModeWarpDescOnly", lang);

        LblWarpSubMode.Text = lang == "ar" ? "خيارات النفق:" : "Tunnel Options:";
        RbWarpWithAds.Content = LocalizationManager.Get("WarpOptionAdBlock", lang);
        RbWarpOnly.Content = LocalizationManager.Get("WarpOptionOnly", lang);
        LblWarpProtocol.Text = LocalizationManager.Get("WarpProtocolLabel", lang);
        RbWarpProtoAuto.Content = LocalizationManager.Get("WarpProtocolAuto", lang);
        RbWarpProtoMasque.Content = LocalizationManager.Get("WarpProtocolMasque", lang);
        RbWarpProtoWireGuard.Content = LocalizationManager.Get("WarpProtocolWireGuard", lang);

        LblWarpEndpoint.Text = LocalizationManager.Get("WarpEndpointLabel", lang);
        UpdateFastestButtonUI();

        TxtModeAdBlockTitle.Text = LocalizationManager.Get("ModeAdBlockOnly", lang);
        TxtModeAdBlockDesc.Text = LocalizationManager.Get("ModeAdBlockOnlyDesc", lang);

        TxtModeVpnOnlyTitle.Text = LocalizationManager.Get("ModeVpnOnly", lang);
        TxtModeVpnOnlyDesc.Text = LocalizationManager.Get("ModeVpnOnlyDesc", lang);

        TxtModeVpnAdBlockTitle.Text = LocalizationManager.Get("ModeVpnAdBlock", lang);
        TxtModeVpnAdBlockDesc.Text = LocalizationManager.Get("ModeVpnAdBlockDesc", lang);

        LblStatDuration.Text = LocalizationManager.Get("StatDuration", lang);
        LblStatAds.Text = LocalizationManager.Get("StatBlockedAds", lang);
        LblStatTrackers.Text = LocalizationManager.Get("StatBlockedTrackers", lang);

        LblDpiStrength.Text = LocalizationManager.Get("DpiStrength", lang);
        RbDpiStable.Content = LocalizationManager.Get("DpiStable", lang);
        RbDpiMedium.Content = LocalizationManager.Get("DpiMedium", lang);
        RbDpiAggressive.Content = LocalizationManager.Get("DpiAggressive", lang);

        TxtSettingsHeader.Text = LocalizationManager.Get("SettingsTitle", lang);
        LblSettingsLang.Text = LocalizationManager.Get("SettingsLanguage", lang);
        LblSettingsTheme.Text = LocalizationManager.Get("SettingsTheme", lang);
        LblSettingsDns.Text = LocalizationManager.Get("SettingsDns", lang);
        LblSettingsVless.Text = LocalizationManager.Get("SettingsVless", lang);
        BtnCloseSettings.Content = LocalizationManager.Get("SettingsClose", lang);

        TxtAppVersion.Text = LocalizationManager.Get("AppVersionLabel", lang) + "v" + UpdateManager.CurrentVersion;
        BtnCheckUpdate.Content = LocalizationManager.Get("SettingsCheckUpdate", lang);
        BtnDownloadUpdate.Content = LocalizationManager.Get("UpdateDownload", lang);

        TxtLogsHeader.Text = lang == "ar" ? "سجل العمليات والتشخيص الفوري" : "Diagnostic & Operation Logs";
        BtnCopyLogs.Content = lang == "ar" ? "نسخ السجل 📋" : "Copy Logs 📋";
        BtnSaveLogs.Content = lang == "ar" ? "حفظ كملف 💾" : "Save File 💾";
        BtnClearLogs.Content = lang == "ar" ? "مسح 🗑" : "Clear 🗑";

        RefreshWarpEndpointsLanguage(lang);
        RefreshWarpEndpointStatusForLanguage(lang);
        UpdateTrayContextMenu();
        UpdateStatusUI();
    }

    private void RefreshWarpEndpointsLanguage(string lang)
    {
        if (CmbWarpEndpoints?.ItemsSource is System.Collections.IEnumerable items)
        {
            bool changed = false;
            foreach (var obj in items)
            {
                if (obj is WarpEndpointItem ep && ep.LocationInfo != null)
                {
                    ep.LocationName = ep.LocationInfo.FormatDisplay(lang);
                    changed = true;
                }
            }
            if (changed)
            {
                var selected = CmbWarpEndpoints.SelectedItem;
                _suppressEndpointSelectionChanged = true;
                try
                {
                    CmbWarpEndpoints.Items.Refresh();
                    CmbWarpEndpoints.SelectedItem = null;
                    CmbWarpEndpoints.SelectedItem = selected;
                }
                finally
                {
                    _suppressEndpointSelectionChanged = false;
                }
            }
        }
    }

    private void SetLocalizedWarpEndpointStatus(string localizationKey, WarpPathCandidate? candidate, string colorHex)
    {
        _lastWarpEndpointStatusKey = localizationKey;
        _lastWarpEndpointStatusCandidate = candidate;
        _lastWarpEndpointStatusColor = colorHex;
        RefreshWarpEndpointStatusForLanguage(_settings.Language);
    }

    private void RefreshWarpEndpointStatusForLanguage(string lang)
    {
        if (TxtWarpEndpointStatus == null) return;

        if (!string.IsNullOrWhiteSpace(_lastWarpEndpointStatusKey))
        {
            if (!string.IsNullOrWhiteSpace(_lastWarpEndpointStatusColor))
            {
                TxtWarpEndpointStatus.Foreground = new SolidColorBrush((Color)ColorConverter.ConvertFromString(_lastWarpEndpointStatusColor)!);
            }

            if (_lastWarpEndpointStatusCandidate != null)
            {
                string label = _lastWarpEndpointStatusCandidate.FormatEndpointLabel();
                string metrics = BuildMetricsSummary(
                    _lastWarpEndpointStatusCandidate.LatencyMs,
                    _lastWarpEndpointStatusCandidate.DownloadMbps,
                    _lastWarpEndpointStatusCandidate.Location?.FormatDisplay(lang)
                );
                TxtWarpEndpointStatus.Text = _lastWarpEndpointStatusKey == "FastestSwitchRestoredPrevious"
                    ? string.Format(LocalizationManager.Get(_lastWarpEndpointStatusKey, lang), label)
                    : string.Format(LocalizationManager.Get(_lastWarpEndpointStatusKey, lang), label, metrics);
            }
            else
            {
                TxtWarpEndpointStatus.Text = LocalizationManager.Get(_lastWarpEndpointStatusKey, lang);
            }
            return;
        }

        if (CmbWarpEndpoints?.SelectedItem is WarpEndpointItem item)
        {
            if (item.WasScanned && item.IsReachable)
            {
                TxtWarpEndpointStatus.Foreground = new SolidColorBrush((Color)ColorConverter.ConvertFromString("#34D399")!);
                string loc = item.LocationInfo != null ? item.LocationInfo.FormatDisplay(lang) : item.LocationName;
                string metrics = BuildMetricsSummary(item.EffectiveLatencyMs, item.DownloadMbps, loc);
                TxtWarpEndpointStatus.Text = string.Format(LocalizationManager.Get("PortScanFoundSpeed", lang), item.Host, item.Port, metrics);
            }
            else if (item.WasScanned && !item.IsReachable)
            {
                TxtWarpEndpointStatus.Foreground = new SolidColorBrush((Color)ColorConverter.ConvertFromString("#F59E0B")!);
                TxtWarpEndpointStatus.Text = lang == "ar"
                    ? $"المنفذ المحدد: {item.Host}:{item.Port} (غير مستجيب حالياً)"
                    : $"Selected endpoint: {item.Host}:{item.Port} (no WireGuard response)";
            }
            else
            {
                TxtWarpEndpointStatus.Foreground = new SolidColorBrush((Color)ColorConverter.ConvertFromString("#34D399")!);
                TxtWarpEndpointStatus.Text = string.Format(
                    lang == "ar" ? "المنفذ المعتمد: {0}:{1}" : "Selected endpoint: {0}:{1}",
                    item.Host,
                    item.Port
                );
            }
        }
    }

    private void ApplyTheme(string theme)
    {
        _settings.Theme = theme;
        _settings.Save();
        TxtThemeIcon.Text = theme == "dark" ? "☀️" : "🌙";
        TxtThemeIcon.Foreground = new SolidColorBrush((Color)ColorConverter.ConvertFromString(theme == "dark" ? "#FBBF24" : "#475569")!);
        ThemeManager.ApplyTheme(Application.Current.Resources, theme);
    }

    private void UpdateStatusUI()
    {
        string lang = _settings.Language;
        switch (_currentState)
        {
            case VpnState.DISCONNECTED:
                TxtStatusTitle.Text = LocalizationManager.Get("StatusDisconnected", lang);
                TxtStatusDesc.Text = lang == "ar" ? "اختر الوضع المناسب ثم اضغط زر الاتصال" : "Select an operation mode and click Connect";
                PowerGlowRing.Stroke = new SolidColorBrush((Color)ColorConverter.ConvertFromString("#EF4444"));
                PowerGlowRing.Opacity = 0.3;
                PowerIcon.Fill = new SolidColorBrush((Color)ColorConverter.ConvertFromString("#EF4444"));
                SetModeControlsEnabled(true);
                break;

            case VpnState.CONNECTING:
                TxtStatusTitle.Text = LocalizationManager.Get("StatusConnecting", lang);
                TxtStatusDesc.Text = lang == "ar" ? "جاري تفعيل إعدادات الشبكة والمحركات..." : "Activating network engines...";
                PowerGlowRing.Stroke = new SolidColorBrush((Color)ColorConverter.ConvertFromString("#F59E0B"));
                PowerGlowRing.Opacity = 0.8;
                PowerIcon.Fill = new SolidColorBrush((Color)ColorConverter.ConvertFromString("#F59E0B"));
                SetModeControlsEnabled(false);
                break;

            case VpnState.CONNECTED:
                TxtStatusTitle.Text = LocalizationManager.Get("StatusConnected", lang);
                TxtStatusDesc.Text = GetActiveModeStatusText(lang);
                PowerGlowRing.Stroke = new SolidColorBrush((Color)ColorConverter.ConvertFromString("#10B981"));
                PowerGlowRing.Opacity = 0.9;
                PowerIcon.Fill = new SolidColorBrush((Color)ColorConverter.ConvertFromString("#10B981"));
                SetModeControlsEnabled(false);
                break;

            case VpnState.RECONNECTING:
                TxtStatusTitle.Text = LocalizationManager.Get("StatusReconnecting", lang);
                TxtStatusDesc.Text = LocalizationManager.Get("StatusReconnectingDesc", lang);
                PowerGlowRing.Stroke = new SolidColorBrush((Color)ColorConverter.ConvertFromString("#F59E0B"));
                PowerGlowRing.Opacity = 0.85;
                PowerIcon.Fill = new SolidColorBrush((Color)ColorConverter.ConvertFromString("#F59E0B"));
                SetModeControlsEnabled(false);
                break;

            case VpnState.DISCONNECTING:
                TxtStatusTitle.Text = LocalizationManager.Get("StatusDisconnecting", lang);
                TxtStatusDesc.Text = lang == "ar" ? "جاري إيقاف المحركات واستعادة الشبكة..." : "Stopping engines and restoring network...";
                PowerGlowRing.Stroke = new SolidColorBrush((Color)ColorConverter.ConvertFromString("#F59E0B"));
                PowerGlowRing.Opacity = 0.6;
                PowerIcon.Fill = new SolidColorBrush((Color)ColorConverter.ConvertFromString("#F59E0B"));
                SetModeControlsEnabled(false);
                break;
        }
    }

    private string GetActiveModeStatusText(string lang)
    {
        string dpiSuffix = _settings.DpiMode switch
        {
            "Aggressive" or "-9" => "(-9)",
            "Medium" or "Compatible" or "-5" => "(-5)",
            _ => "(-1)"
        };

        return _settings.SelectedMode switch
        {
            AppOperationMode.WARP_AND_ADBLOCK => FormatWarpConnectedStatusText(lang),
            AppOperationMode.ADBLOCK_ONLY => lang == "ar" ? "حظر الإعلانات محلياً (اتصال مباشر 100%)" : "AdBlock Active (100% Direct Line)",
            AppOperationMode.VPN_ONLY => lang == "ar" ? $"تجاوز الحجب GoodbyeDPI نشط {dpiSuffix}" : $"GoodbyeDPI Bypass Active {dpiSuffix}",
            AppOperationMode.VPN_AND_ADBLOCK => lang == "ar" ? $"تجاوز الحجب GoodbyeDPI {dpiSuffix} + تصفية الإعلانات نشطة" : $"GoodbyeDPI {dpiSuffix} + Local AdBlock Active",
            AppOperationMode.CUSTOM_VLESS => lang == "ar" ? "خادم VLESS مخصص + تصفية الإعلانات نشطة" : "Custom VLESS Proxy Active",
            _ => lang == "ar" ? "الاتصال نشط ومحمي" : "Connection Active"
        };
    }

    private string FormatWarpConnectedStatusText(string lang)
    {
        string baseText = _settings.WarpEnableAdBlock
            ? (lang == "ar" ? "نفق كلاود فلير + تصفية الإعلانات نشطة" : "Cloudflare WARP + AdBlock Active")
            : (lang == "ar" ? "نفق كلاود فلير نشط (أقصى سرعة)" : "Cloudflare WARP Active (Max Speed)");

        string suffix = _activeWarpLocation != null
            ? _activeWarpLocation.FormatDisplay(lang)
            : "";

        if (_activeWarpLatencyMs > 0)
        {
            string latText = $"{_activeWarpLatencyMs} ms";
            suffix = string.IsNullOrWhiteSpace(suffix)
                ? latText
                : $"{suffix} • {latText}";
        }

        if (!string.IsNullOrWhiteSpace(_activeWarpProtocolLabel))
        {
            suffix = string.IsNullOrWhiteSpace(suffix)
                ? $"[{_activeWarpProtocolLabel}]"
                : $"{suffix} [{_activeWarpProtocolLabel}]";
        }

        return string.IsNullOrWhiteSpace(suffix) ? baseText : $"{baseText} — {suffix}";
    }

    private void SetModeControlsEnabled(bool enabled)
    {
        CardModeWarp.Opacity = enabled ? 1.0 : 0.6;
        CardModeAdBlock.Opacity = enabled ? 1.0 : 0.6;
        CardModeVpnOnly.Opacity = enabled ? 1.0 : 0.6;
        CardModeVpnAdBlock.Opacity = enabled ? 1.0 : 0.6;
        WarpSubModeRow.IsEnabled = enabled;
        WarpSubModeRow.Opacity = enabled ? 1.0 : 0.6;
        WarpProtocolRow.IsEnabled = enabled;
        WarpProtocolRow.Opacity = enabled ? 1.0 : 0.6;
        CmbWarpEndpoints.IsEnabled = enabled;
        CmbWarpEndpoints.Opacity = enabled ? 1.0 : 0.6;
        DpiSubModeContainer.IsEnabled = enabled;
        UpdateFastestButtonUI();
    }

    private void UpdateFastestButtonUI()
    {
        if (BtnScanWarpPorts == null || TxtScanButton == null || TxtScanIcon == null || _settings == null) return;

        string lang = _settings.Language;

        if (_isOptimizingWarp)
        {
            BtnScanWarpPorts.IsEnabled = false;
            BtnScanWarpPorts.Opacity = 0.8;
            BtnScanWarpPorts.Background = new SolidColorBrush((Color)ColorConverter.ConvertFromString("#0284C7")!);
            TxtScanIcon.Text = "⏳";
            TxtScanButton.Text = LocalizationManager.Get(_isSwitchingWarp ? "SwitchingToFastest" : "SearchingFastest", lang);
            return;
        }

        if (_currentState == VpnState.CONNECTED && _settings.SelectedMode == AppOperationMode.WARP_AND_ADBLOCK)
        {
            BtnScanWarpPorts.IsEnabled = true;
            BtnScanWarpPorts.Opacity = 1.0;
            BtnScanWarpPorts.Background = new SolidColorBrush((Color)ColorConverter.ConvertFromString("#F97316")!);
            TxtScanIcon.Text = "⚡";
            TxtScanButton.Text = LocalizationManager.Get("BtnSwitchFastest", lang);
            return;
        }

        if (_currentState == VpnState.DISCONNECTED)
        {
            BtnScanWarpPorts.IsEnabled = true;
            BtnScanWarpPorts.Opacity = 1.0;
            BtnScanWarpPorts.Background = new SolidColorBrush((Color)ColorConverter.ConvertFromString("#10B981")!);
            TxtScanIcon.Text = "⚡";
            TxtScanButton.Text = LocalizationManager.Get("BtnConnectFastest", lang);
            return;
        }

        BtnScanWarpPorts.IsEnabled = false;
        BtnScanWarpPorts.Opacity = 0.5;
        BtnScanWarpPorts.Background = new SolidColorBrush((Color)ColorConverter.ConvertFromString("#10B981")!);
        TxtScanIcon.Text = "⚡";
        TxtScanButton.Text = LocalizationManager.Get("BtnConnectFastest", lang);
    }

    private void SetSelectedModeUI(AppOperationMode mode)
    {
        _settings.SelectedMode = mode;
        _settings.Save();

        RbModeWarp.IsChecked = (mode == AppOperationMode.WARP_AND_ADBLOCK);
        RbModeAdBlock.IsChecked = (mode == AppOperationMode.ADBLOCK_ONLY);
        RbModeVpnOnly.IsChecked = (mode == AppOperationMode.VPN_ONLY);
        RbModeVpnAdBlock.IsChecked = (mode == AppOperationMode.VPN_AND_ADBLOCK);

        var defaultBorder = (Brush)FindResource("CardBorderBrush");
        var activeBorder = new SolidColorBrush((Color)ColorConverter.ConvertFromString("#10B981"));

        CardModeWarp.BorderBrush = (mode == AppOperationMode.WARP_AND_ADBLOCK) ? activeBorder : defaultBorder;
        CardModeAdBlock.BorderBrush = (mode == AppOperationMode.ADBLOCK_ONLY) ? activeBorder : defaultBorder;
        CardModeVpnOnly.BorderBrush = (mode == AppOperationMode.VPN_ONLY) ? activeBorder : defaultBorder;
        CardModeVpnAdBlock.BorderBrush = (mode == AppOperationMode.VPN_AND_ADBLOCK) ? activeBorder : defaultBorder;

        WarpSubModeContainer.Visibility = (mode == AppOperationMode.WARP_AND_ADBLOCK)
            ? Visibility.Visible
            : Visibility.Collapsed;

        if (_settings.WarpEnableAdBlock)
        {
            RbWarpWithAds.IsChecked = true;
        }
        else
        {
            RbWarpOnly.IsChecked = true;
        }

        if (string.Equals(_settings.WarpProtocol, "MASQUE", StringComparison.OrdinalIgnoreCase))
        {
            RbWarpProtoMasque.IsChecked = true;
        }
        else if (string.Equals(_settings.WarpProtocol, "WireGuard", StringComparison.OrdinalIgnoreCase))
        {
            RbWarpProtoWireGuard.IsChecked = true;
        }
        else
        {
            RbWarpProtoAuto.IsChecked = true;
        }

        DpiSubModeContainer.Visibility = (mode == AppOperationMode.VPN_ONLY || mode == AppOperationMode.VPN_AND_ADBLOCK)
            ? Visibility.Visible
            : Visibility.Collapsed;

        if (_settings.DpiMode == "Aggressive" || _settings.DpiMode == "-9")
        {
            RbDpiAggressive.IsChecked = true;
        }
        else if (_settings.DpiMode == "Medium" || _settings.DpiMode == "Compatible" || _settings.DpiMode == "-5")
        {
            RbDpiMedium.IsChecked = true;
        }
        else
        {
            RbDpiStable.IsChecked = true;
        }
    }

    private void WarpMode_Checked(object sender, RoutedEventArgs e)
    {
        if (_settings == null) return;
        _settings.WarpEnableAdBlock = (RbWarpWithAds?.IsChecked == true);
        _settings.Save();

        string lang = _settings.Language;
        TxtModeWarpDesc.Text = _settings.WarpEnableAdBlock
            ? LocalizationManager.Get("ModeWarpDescWithAds", lang)
            : LocalizationManager.Get("ModeWarpDescOnly", lang);
    }

    private void WarpProtocol_Checked(object sender, RoutedEventArgs e)
    {
        if (_settings == null || RbWarpProtoAuto == null) return;

        if (RbWarpProtoMasque?.IsChecked == true)
        {
            _settings.WarpProtocol = "MASQUE";
        }
        else if (RbWarpProtoWireGuard?.IsChecked == true)
        {
            _settings.WarpProtocol = "WireGuard";
        }
        else
        {
            _settings.WarpProtocol = "Auto";
        }
        _settings.Save();
    }

    private void InitializeEndpointsUI()
    {
        try
        {
            var endpoints = WarpManager.GetDefaultEndpoints(_settings.WarpEndpointHost, _settings.WarpEndpointPort);
            CmbWarpEndpoints.ItemsSource = endpoints;

            var selected = endpoints.FirstOrDefault(x => x.Host == _settings.WarpEndpointHost && x.Port == _settings.WarpEndpointPort)
                           ?? endpoints.FirstOrDefault();
            if (selected != null)
            {
                CmbWarpEndpoints.SelectedItem = selected;
            }

            TxtWarpEndpointStatus.Text = string.Format(
                _settings.Language == "ar" ? "المنفذ المعتمد: {0}:{1}" : "Selected endpoint: {0}:{1}",
                _settings.WarpEndpointHost,
                _settings.WarpEndpointPort
            );
        }
        catch { }
    }

    private void CmbWarpEndpoints_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (_suppressEndpointSelectionChanged) return;

        if (CmbWarpEndpoints.SelectedItem is WarpEndpointItem item)
        {
            _lastWarpEndpointStatusKey = null;
            _lastWarpEndpointStatusCandidate = null;
            _settings.WarpEndpointHost = item.Host;
            _settings.WarpEndpointPort = item.Port;
            _settings.Save();
            RefreshWarpEndpointStatusForLanguage(_settings.Language);
        }
    }

    private void SetEndpointsDropdownSource(System.Collections.Generic.List<WarpEndpointItem> endpoints, string? preferredHost = null, int preferredPort = 0)
    {
        if (endpoints.Count == 0) return;

        _suppressEndpointSelectionChanged = true;
        try
        {
            CmbWarpEndpoints.ItemsSource = endpoints;
            WarpEndpointItem? target = null;
            if (!string.IsNullOrWhiteSpace(preferredHost) && preferredPort > 0)
            {
                target = endpoints.FirstOrDefault(x =>
                    string.Equals(x.Host, preferredHost, StringComparison.OrdinalIgnoreCase) &&
                    x.Port == preferredPort);
            }

            target ??= endpoints.FirstOrDefault(x => x.IsReachable)
                       ?? endpoints.FirstOrDefault(x =>
                           string.Equals(x.Host, _settings.WarpEndpointHost, StringComparison.OrdinalIgnoreCase) &&
                           x.Port == _settings.WarpEndpointPort)
                       ?? endpoints.FirstOrDefault();

            if (target != null)
            {
                CmbWarpEndpoints.SelectedItem = target;
            }
        }
        finally
        {
            _suppressEndpointSelectionChanged = false;
        }
    }

    private static string BuildEndpointMetricsText(WarpEndpointItem item)
    {
        return BuildMetricsSummary(item.EffectiveLatencyMs, item.DownloadMbps, item.LocationName);
    }

    private string BuildCandidateMetricsText(WarpPathCandidate candidate)
    {
        return BuildMetricsSummary(
            candidate.LatencyMs,
            candidate.DownloadMbps,
            candidate.Location?.FormatDisplay(_settings.Language)
        );
    }

    private static string BuildMetricsSummary(long latencyMs, double downloadMbps, string? locationName)
    {
        var parts = new System.Collections.Generic.List<string>();
        if (latencyMs > 0) parts.Add($"{latencyMs} ms");
        if (downloadMbps > 0) parts.Add($"{downloadMbps:F1} Mbps");
        if (!string.IsNullOrWhiteSpace(locationName)) parts.Add(locationName);
        return string.Join(" | ", parts);
    }

    private async void BtnScanWarpPorts_Click(object sender, MouseButtonEventArgs e)
    {
        e.Handled = true;
        if (_isOptimizingWarp) return;

        if (_currentState == VpnState.DISCONNECTED)
        {
            await ConnectToFastestWarpAsync();
            return;
        }

        if (_currentState == VpnState.CONNECTED && _settings.SelectedMode == AppOperationMode.WARP_AND_ADBLOCK)
        {
            await SwitchToFastestWhileConnectedAsync();
            return;
        }

        string notice = LocalizationManager.Get("LockNotice", _settings.Language);
        MessageBox.Show(this, notice, LocalizationManager.Get("AppName", _settings.Language), MessageBoxButton.OK, MessageBoxImage.Information);
    }

    private async Task ConnectToFastestWarpAsync()
    {
        string lang = _settings.Language;
        string protocol = _settings.WarpProtocol ?? "Auto";
        bool allowMasque = !string.Equals(protocol, "WireGuard", StringComparison.OrdinalIgnoreCase);
        bool allowWireGuard = !string.Equals(protocol, "MASQUE", StringComparison.OrdinalIgnoreCase);

        CancelWarpOptimization();
        var cts = new CancellationTokenSource();
        _warpOptimizeCts = cts;
        _isOptimizingWarp = true;
        _isSwitchingWarp = false;
        SetModeControlsEnabled(false);

        WarpPathCandidate? winningCandidate = null;
        bool proceedToConnect = false;

        try
        {
            TxtStatusDesc.Text = LocalizationManager.Get("ScanningPortsReal", lang);
            TxtWarpEndpointStatus.Foreground = new SolidColorBrush((Color)ColorConverter.ConvertFromString("#38BDF8")!);
            TxtWarpEndpointStatus.Text = LocalizationManager.Get("ScanningPortsReal", lang);

            Task<System.Collections.Generic.List<WarpEndpointItem>>? wgScanTask = allowWireGuard
                ? WarpManager.ScanEndpointsAsync(_baseDir, lang, cancellationToken: cts.Token)
                : null;
            Task<(WarpConnectivityResult Result, bool UsedHttp2)>? masqueProbeTask = allowMasque
                ? UsqueManager.VerifyMasqueConnectivityAsync(_baseDir, allowHttp2Fallback: true, timeoutMs: 6500, measureSpeed: true)
                : null;

            var pendingTasks = new System.Collections.Generic.List<Task>();
            if (wgScanTask != null) pendingTasks.Add(wgScanTask);
            if (masqueProbeTask != null) pendingTasks.Add(masqueProbeTask);
            if (pendingTasks.Count > 0)
            {
                await Task.WhenAll(pendingTasks).ConfigureAwait(true);
            }

            if (cts.IsCancellationRequested || _currentState != VpnState.DISCONNECTED)
            {
                return;
            }

            var candidates = new System.Collections.Generic.List<WarpPathCandidate>();

            if (masqueProbeTask != null)
            {
                var (mRes, usedH2) = masqueProbeTask.Result;
                if (mRes.Success)
                {
                    candidates.Add(new WarpPathCandidate
                    {
                        IsMasque = true,
                        MasqueUseHttp2 = usedH2,
                        Host = UsqueManager.ReadEndpointHost(UsqueManager.ResolveDefaultConfigPath(), usedH2),
                        Port = 443,
                        LatencyMs = Math.Max(1, mRes.LatencyMs),
                        DownloadMbps = mRes.DownloadMbps,
                        Location = mRes.Location
                    });
                }
            }

            if (wgScanTask != null)
            {
                var endpoints = wgScanTask.Result;
                if (endpoints.Count > 0)
                {
                    var reachableWg = endpoints.Where(x => x.IsReachable).ToList();
                    var speedVerifiedWg = reachableWg.Where(x => x.DownloadMbps > 0).ToList();
                    var wgPool = speedVerifiedWg.Count > 0 ? speedVerifiedWg : reachableWg;
                    foreach (var ep in wgPool)
                    {
                        candidates.Add(ep.ToCandidate());
                    }

                    var topWg = reachableWg.FirstOrDefault();
                    if (topWg != null)
                    {
                        _settings.WarpEndpointHost = topWg.Host;
                        _settings.WarpEndpointPort = topWg.Port;
                        _settings.Save();
                    }
                    SetEndpointsDropdownSource(endpoints, topWg?.Host, topWg?.Port ?? 0);
                }
            }

            winningCandidate = WarpFastestSelector.SelectBestCandidate(candidates);
            if (winningCandidate == null)
            {
                TxtWarpEndpointStatus.Foreground = new SolidColorBrush((Color)ColorConverter.ConvertFromString("#F59E0B")!);
                TxtWarpEndpointStatus.Text = LocalizationManager.Get(
                    allowWireGuard ? "PortScanNoneFound" : "FastestNoWorkingPath",
                    lang
                );
                return;
            }

            if (!winningCandidate.IsMasque)
            {
                _settings.WarpEndpointHost = winningCandidate.Host;
                _settings.WarpEndpointPort = winningCandidate.Port;
                _settings.Save();
                if (CmbWarpEndpoints.ItemsSource is System.Collections.Generic.List<WarpEndpointItem> currentList)
                {
                    SetEndpointsDropdownSource(currentList, winningCandidate.Host, winningCandidate.Port);
                }
            }

            proceedToConnect = true;
        }
        catch (OperationCanceledException) { }
        catch (Exception ex)
        {
            AppLogger.Warn($"[WARP] Connect-fastest scan failed: {ex.Message}");
        }
        finally
        {
            _isOptimizingWarp = false;
            _isSwitchingWarp = false;
            if (ReferenceEquals(_warpOptimizeCts, cts))
            {
                _warpOptimizeCts = null;
            }
            cts.Dispose();

            if (!proceedToConnect && _currentState == VpnState.DISCONNECTED)
            {
                UpdateStatusUI();
            }
        }

        if (proceedToConnect && winningCandidate != null && _currentState == VpnState.DISCONNECTED)
        {
            await StartConnectionAsync(preferredWarpTarget: winningCandidate);
            if (_currentState == VpnState.CONNECTED && _settings.SelectedMode == AppOperationMode.WARP_AND_ADBLOCK)
            {
                if (winningCandidate.LatencyMs > 0 && (_activeWarpLatencyMs <= 0 || winningCandidate.LatencyMs < _activeWarpLatencyMs))
                {
                    _activeWarpLatencyMs = winningCandidate.LatencyMs;
                    UpdateStatusUI();
                }

                var activeDisplay = new WarpPathCandidate
                {
                    IsMasque = _activeWarpIsMasque,
                    MasqueUseHttp2 = _activeWarpMasqueHttp2,
                    Host = _activeWarpEndpointHost,
                    Port = _activeWarpEndpointPort,
                    LatencyMs = _activeWarpLatencyMs > 0 ? _activeWarpLatencyMs : winningCandidate.LatencyMs,
                    DownloadMbps = winningCandidate.DownloadMbps,
                    Location = _activeWarpLocation ?? winningCandidate.Location
                };

                SetLocalizedWarpEndpointStatus("FastestConnectedSuccess", activeDisplay, "#34D399");
            }
        }
    }

    private async Task SwitchToFastestWhileConnectedAsync()
    {
        if (_currentState != VpnState.CONNECTED || _settings.SelectedMode != AppOperationMode.WARP_AND_ADBLOCK) return;

        string lang = _settings.Language;
        string protocol = _settings.WarpProtocol ?? "Auto";
        bool allowMasque = !string.Equals(protocol, "WireGuard", StringComparison.OrdinalIgnoreCase);
        bool allowWireGuard = !string.Equals(protocol, "MASQUE", StringComparison.OrdinalIgnoreCase);
        bool withAdBlock = _settings.WarpEnableAdBlock;

        bool prevWasMasque = _activeWarpIsMasque;
        bool prevMasqueHttp2 = _activeWarpMasqueHttp2;
        string prevHost = string.IsNullOrWhiteSpace(_activeWarpEndpointHost) ? _settings.WarpEndpointHost : _activeWarpEndpointHost;
        int prevPort = _activeWarpEndpointPort > 0 ? _activeWarpEndpointPort : _settings.WarpEndpointPort;
        WarpLocationInfo? prevLocation = _activeWarpLocation;
        long prevLatencyMs = _activeWarpLatencyMs;

        CancelWarpOptimization();
        var cts = new CancellationTokenSource();
        _warpOptimizeCts = cts;
        _isOptimizingWarp = true;
        _isSwitchingWarp = false;
        UpdateFastestButtonUI();

        try
        {
            TxtWarpEndpointStatus.Foreground = new SolidColorBrush((Color)ColorConverter.ConvertFromString("#38BDF8")!);
            TxtWarpEndpointStatus.Text = LocalizationManager.Get("ScanningCurrentAndAlternatives", lang);
            TxtStatusDesc.Text = LocalizationManager.Get("ScanningCurrentAndAlternatives", lang);

            // 1. Measure the currently active tunnel through its live local proxy on port 2080
            var currentProbeTask = _singbox.ProbeWarpThroughRunningProxyAsync(2080, timeoutMs: 4500, measureSpeed: true);

            // 2. Simultaneously probe WireGuard endpoints directly outside TUN (with isolated probe identity)
            Task<System.Collections.Generic.List<WarpEndpointItem>>? wgScanTask = allowWireGuard
                ? WarpManager.ScanEndpointsAsync(
                    _baseDir,
                    lang,
                    excludeSpeedProbeHost: prevWasMasque ? null : prevHost,
                    excludeSpeedProbePort: prevWasMasque ? 0 : prevPort,
                    cancellationToken: cts.Token,
                    isolateProbeIdentity: true)
                : null;

            // 3. Probe MASQUE directly outside TUN when eligible
            Task<(WarpConnectivityResult Result, bool UsedHttp2)>? masqueProbeTask = null;
            Task<WarpConnectivityResult>? masqueAltTransportTask = null;
            bool masqueAltIsHttp2 = false;

            if (allowMasque && !prevWasMasque)
            {
                masqueProbeTask = UsqueManager.VerifyMasqueConnectivityAsync(
                    _baseDir,
                    allowHttp2Fallback: true,
                    timeoutMs: 6500,
                    measureSpeed: true);
            }
            else if (allowMasque && prevWasMasque && prevMasqueHttp2)
            {
                // Currently on MASQUE HTTP/2: check whether HTTP/3 QUIC recovered and is faster
                masqueAltIsHttp2 = false;
                masqueAltTransportTask = UsqueManager.VerifyMasqueTransportAsync(
                    _baseDir,
                    useHttp2: false,
                    timeoutMs: 6000,
                    measureSpeed: true);
            }

            var probeTasks = new System.Collections.Generic.List<Task> { currentProbeTask };
            if (wgScanTask != null) probeTasks.Add(wgScanTask);
            if (masqueProbeTask != null) probeTasks.Add(masqueProbeTask);
            if (masqueAltTransportTask != null) probeTasks.Add(masqueAltTransportTask);
            await Task.WhenAll(probeTasks).ConfigureAwait(true);

            if (cts.IsCancellationRequested || _currentState != VpnState.CONNECTED)
            {
                return;
            }

            var currentProbe = currentProbeTask.Result;
            WarpPathCandidate? currentCandidate = currentProbe.Success
                ? new WarpPathCandidate
                {
                    IsMasque = prevWasMasque,
                    MasqueUseHttp2 = prevMasqueHttp2,
                    Host = prevHost,
                    Port = prevWasMasque ? 443 : prevPort,
                    LatencyMs = Math.Max(1, currentProbe.LatencyMs),
                    DownloadMbps = currentProbe.DownloadMbps,
                    Location = currentProbe.Location ?? prevLocation
                }
                : null;

            // If locked to MASQUE HTTP/3 and current tunnel looks degraded, also test HTTP/2 as an alternative
            if (allowMasque && prevWasMasque && !prevMasqueHttp2 &&
                masqueAltTransportTask == null &&
                (currentCandidate == null || currentCandidate.LatencyMs > 250 || (currentCandidate.DownloadMbps > 0 && currentCandidate.DownloadMbps < 5.0)))
            {
                masqueAltIsHttp2 = true;
                var h2Probe = await UsqueManager.VerifyMasqueTransportAsync(
                    _baseDir,
                    useHttp2: true,
                    timeoutMs: 6000,
                    measureSpeed: true).ConfigureAwait(true);
                if (cts.IsCancellationRequested || _currentState != VpnState.CONNECTED) return;
                masqueAltTransportTask = Task.FromResult(h2Probe);
            }

            var candidates = new System.Collections.Generic.List<WarpPathCandidate>();

            if (masqueProbeTask != null)
            {
                var (mRes, usedH2) = masqueProbeTask.Result;
                if (mRes.Success)
                {
                    candidates.Add(new WarpPathCandidate
                    {
                        IsMasque = true,
                        MasqueUseHttp2 = usedH2,
                        Host = UsqueManager.ReadEndpointHost(UsqueManager.ResolveDefaultConfigPath(), usedH2),
                        Port = 443,
                        LatencyMs = Math.Max(1, mRes.LatencyMs),
                        DownloadMbps = mRes.DownloadMbps,
                        Location = mRes.Location
                    });
                }
            }

            if (masqueAltTransportTask != null && masqueAltTransportTask.Result.Success)
            {
                var altRes = masqueAltTransportTask.Result;
                candidates.Add(new WarpPathCandidate
                {
                    IsMasque = true,
                    MasqueUseHttp2 = masqueAltIsHttp2,
                    Host = UsqueManager.ReadEndpointHost(UsqueManager.ResolveDefaultConfigPath(), masqueAltIsHttp2),
                    Port = 443,
                    LatencyMs = Math.Max(1, altRes.LatencyMs),
                    DownloadMbps = altRes.DownloadMbps,
                    Location = altRes.Location
                });
            }

            if (wgScanTask != null)
            {
                var endpoints = wgScanTask.Result;
                if (endpoints.Count > 0)
                {
                    var reachableWg = endpoints.Where(x => x.IsReachable).ToList();
                    var speedVerifiedWg = reachableWg.Where(x => x.DownloadMbps > 0).ToList();
                    var wgPool = speedVerifiedWg.Count > 0 ? speedVerifiedWg : reachableWg;
                    foreach (var ep in wgPool)
                    {
                        candidates.Add(ep.ToCandidate());
                    }

                    SetEndpointsDropdownSource(
                        endpoints,
                        prevWasMasque ? null : prevHost,
                        prevWasMasque ? 0 : prevPort
                    );
                }
            }

            var decision = WarpFastestSelector.EvaluateSwitchWithCooldown(
                currentCandidate,
                candidates,
                _lastWarpLiveSwitchUtc,
                WarpLiveSwitchCooldown);

            if (decision.Action == WarpSwitchAction.AlreadyFastest)
            {
                var active = decision.Target ?? currentCandidate ?? new WarpPathCandidate
                {
                    IsMasque = prevWasMasque,
                    MasqueUseHttp2 = prevMasqueHttp2,
                    Host = prevHost,
                    Port = prevWasMasque ? 443 : prevPort,
                    LatencyMs = prevLatencyMs,
                    Location = prevLocation
                };

                if (active.LatencyMs > 0) _activeWarpLatencyMs = active.LatencyMs;
                if (active.Location != null) _activeWarpLocation = active.Location;
                UpdateStatusUI();

                SetLocalizedWarpEndpointStatus("FastestAlreadyActive", active, "#34D399");
                AppLogger.Info($"[WARP] Current path is already optimal: {active.FormatEndpointLabel()} ({BuildCandidateMetricsText(active)})");
                return;
            }

            if (decision.Action == WarpSwitchAction.NoneAvailable || decision.Target == null)
            {
                UpdateStatusUI();
                TxtWarpEndpointStatus.Foreground = new SolidColorBrush((Color)ColorConverter.ConvertFromString("#F59E0B")!);
                TxtWarpEndpointStatus.Text = LocalizationManager.Get("FastestNoWorkingPath", lang);
                return;
            }

            var target = decision.Target;
            _isSwitchingWarp = true;
            UpdateFastestButtonUI();
            TxtWarpEndpointStatus.Foreground = new SolidColorBrush((Color)ColorConverter.ConvertFromString("#38BDF8")!);
            TxtWarpEndpointStatus.Text = LocalizationManager.Get("SwitchingToFastest", lang);
            TxtStatusDesc.Text = LocalizationManager.Get("SwitchingToFastest", lang);

            AppLogger.Info($"[WARP] Switching live session to faster path: {target.FormatEndpointLabel()} ({BuildCandidateMetricsText(target)})");

            var (switched, restored, switchErr) = await Task.Run(async () =>
            {
                WatchdogService.StopWatchdog();
                // Keep Ubour-tun up in warp-block mode (zero-ms leak guard) while preparing the new path.
                if (!await _singbox.SetWarpLeakGuardBlockedAsync(true).ConfigureAwait(false))
                {
                    _singbox.StartWarpLeakGuard(_baseDir);
                }
                _usque.Stop();
                if (withAdBlock) _adBlock.Stop();

                (bool ok, string? err) = target.IsMasque
                    ? await TryConnectWarpViaMasqueAsync(withAdBlock, useHttp2: target.MasqueUseHttp2).ConfigureAwait(false)
                    : await TryConnectWarpViaWireGuardAsync(withAdBlock, target.Host, target.Port, skipPreflight: target.DownloadMbps > 0).ConfigureAwait(false);

                if (ok)
                {
                    return (Switched: true, Restored: false, Error: (string?)null);
                }

                AppLogger.Warn($"[WARP] Switch to {target.FormatEndpointLabel()} failed ({err}); restoring previous working path...");
                if (cts.IsCancellationRequested)
                {
                    return (Switched: false, Restored: false, Error: err);
                }

                if (!_singbox.IsRunning || !_singbox.IsLeakGuardActive)
                {
                    _singbox.StartWarpLeakGuard(_baseDir);
                }

                (bool rollbackOk, string? rollbackErr) = prevWasMasque
                    ? await TryConnectWarpViaMasqueAsync(withAdBlock, useHttp2: prevMasqueHttp2).ConfigureAwait(false)
                    : await TryConnectWarpViaWireGuardAsync(withAdBlock, prevHost, prevPort, skipPreflight: true).ConfigureAwait(false);

                return (Switched: false, Restored: rollbackOk, Error: rollbackOk ? err : (rollbackErr ?? err));
            }).ConfigureAwait(true);

            if (switched)
            {
                _lastWarpLiveSwitchUtc = DateTime.UtcNow;
                if (!target.IsMasque)
                {
                    _settings.WarpEndpointHost = target.Host;
                    _settings.WarpEndpointPort = target.Port;
                    _settings.Save();
                    if (CmbWarpEndpoints.ItemsSource is System.Collections.Generic.List<WarpEndpointItem> currentList)
                    {
                        SetEndpointsDropdownSource(currentList, target.Host, target.Port);
                    }
                }

                if (target.LatencyMs > 0 && (_activeWarpLatencyMs <= 0 || target.LatencyMs < _activeWarpLatencyMs))
                {
                    _activeWarpLatencyMs = target.LatencyMs;
                }
                if (_activeWarpLocation == null && target.Location != null)
                {
                    _activeWarpLocation = target.Location;
                }

                WatchdogService.StartWatchdog(_singbox?.OwnedProcess, _usque?.OwnedProcess, _goodbyeDpi?.OwnedProcess);
                UpdateStatusUI();

                SetLocalizedWarpEndpointStatus("FastestSwitchedSuccess", target, "#34D399");
            }
            else if (restored)
            {
                if (_activeWarpLatencyMs <= 0 && prevLatencyMs > 0) _activeWarpLatencyMs = prevLatencyMs;
                WatchdogService.StartWatchdog(_singbox?.OwnedProcess, _usque?.OwnedProcess, _goodbyeDpi?.OwnedProcess);
                UpdateStatusUI();

                var prevCandidate = new WarpPathCandidate
                {
                    IsMasque = prevWasMasque,
                    MasqueUseHttp2 = prevMasqueHttp2,
                    Host = prevHost,
                    Port = prevWasMasque ? 443 : prevPort,
                    LatencyMs = prevLatencyMs,
                    Location = prevLocation
                };
                SetLocalizedWarpEndpointStatus("FastestSwitchRestoredPrevious", prevCandidate, "#F59E0B");
            }
            else
            {
                await StopConnectionAsync();
                if (!string.IsNullOrWhiteSpace(switchErr) && !cts.IsCancellationRequested)
                {
                    MessageBox.Show(this, switchErr, LocalizationManager.Get("AppName", lang), MessageBoxButton.OK, MessageBoxImage.Warning);
                }
            }
        }
        catch (OperationCanceledException) { }
        catch (Exception ex)
        {
            AppLogger.Error($"[WARP] Mid-session fastest switch error: {ex.Message}");
            if (_currentState == VpnState.CONNECTED)
            {
                UpdateStatusUI();
            }
        }
        finally
        {
            _isOptimizingWarp = false;
            _isSwitchingWarp = false;
            if (ReferenceEquals(_warpOptimizeCts, cts))
            {
                _warpOptimizeCts = null;
            }
            cts.Dispose();
            UpdateFastestButtonUI();
        }
    }


    private void DpiMode_Checked(object sender, RoutedEventArgs e)
    {
        if (_settings == null) return;
        if (RbDpiAggressive?.IsChecked == true)
        {
            _settings.DpiMode = "Aggressive";
        }
        else if (RbDpiMedium?.IsChecked == true)
        {
            _settings.DpiMode = "Medium";
        }
        else
        {
            _settings.DpiMode = "Stable";
        }
        _settings.Save();
    }

    private void CardMode_Click(object sender, MouseButtonEventArgs e)
    {
        if (_currentState == VpnState.CONNECTED || _currentState == VpnState.CONNECTING || _currentState == VpnState.RECONNECTING || _isOptimizingWarp)
        {
            string notice = LocalizationManager.Get("LockNotice", _settings.Language);
            MessageBox.Show(this, notice, LocalizationManager.Get("AppName", _settings.Language), MessageBoxButton.OK, MessageBoxImage.Information);
            return;
        }

        if (sender is Border border && border.Tag != null)
        {
            int modeInt = int.Parse(border.Tag.ToString()!);
            SetSelectedModeUI((AppOperationMode)modeInt);
        }
    }

    private async void BtnPower_Click(object sender, RoutedEventArgs e)
    {
        if (_isSwitchingWarp) return;

        if (_currentState == VpnState.DISCONNECTED)
        {
            if (_isOptimizingWarp)
            {
                CancelWarpOptimization();
                return;
            }
            await StartConnectionAsync();
        }
        else if (_currentState == VpnState.CONNECTED || _currentState == VpnState.RECONNECTING)
        {
            CancelWarpOptimization();
            StopWarpHealthMonitor();
            await StopConnectionAsync();
        }
    }

    private async Task StartConnectionAsync(WarpPathCandidate? preferredWarpTarget = null)
    {
        _currentState = VpnState.CONNECTING;
        UpdateStatusUI();

        await Task.Delay(300);

        bool success = false;
        string? failureReason = null;

        try
        {
            string dnsServer = _settings.SelectedDns;
            AdBlockEngine.ResetStats();

            switch (_settings.SelectedMode)
            {
                case AppOperationMode.ADBLOCK_ONLY:
                    success = await Task.Run(() =>
                    {
                        // 1. Start DNS Filter Server (UDP + TCP)
                        bool dnsOk = _adBlock.Start(upstreamDns: dnsServer, port: 53);
                        if (!dnsOk || !_adBlock.VerifyHealth(53, 2000))
                        {
                            failureReason = "فشل فتح منفذ خادم الأسماء المحلي 53 (UDP/TCP)";
                            _adBlock.Stop();
                            return false;
                        }

                        // 2. Start sing-box Local Routing Engine
                        bool sbOk = _singbox.StartAdBlockOnly(_baseDir);
                        if (!sbOk || !_singbox.VerifyRunning(2080, 2500))
                        {
                            failureReason = "فشل تشغيل محرك التوجيه sing-box على المنفذ 2080";
                            _singbox.Stop();
                            _adBlock.Stop();
                            return false;
                        }

                        // 3. Set and Verify Local DNS
                        bool netOk = DnsManager.SetLocalDns();
                        if (!netOk)
                        {
                            failureReason = "فشل ضبط إعدادات كارت الشبكة على الخادم المحلي";
                            _singbox.Stop();
                            _adBlock.Stop();
                            DnsManager.RestoreDns();
                            return false;
                        }

                        return true;
                    });
                    break;

                case AppOperationMode.WARP_AND_ADBLOCK:
                {
                    var (warpOk, warpErr) = await StartWarpConnectionAsync(_settings.WarpEnableAdBlock, preferredWarpTarget);
                    success = warpOk;
                    if (!warpOk) failureReason = warpErr;
                    break;
                }

                case AppOperationMode.VPN_AND_ADBLOCK:
                    success = await Task.Run(() =>
                    {
                        bool dpiOk = _goodbyeDpi.Start(_baseDir, mode: _settings.DpiMode);
                        if (!dpiOk)
                        {
                            failureReason = "فشل تشغيل محرك فك الحجب GoodbyeDPI";
                            return false;
                        }

                        bool dnsOk = _adBlock.Start(upstreamDns: dnsServer, port: 53);
                        if (!dnsOk || !_adBlock.VerifyHealth(53, 2000))
                        {
                            failureReason = "فشل فتح منفذ خادم الأسماء المحلي 53";
                            _adBlock.Stop();
                            _goodbyeDpi.Stop();
                            return false;
                        }

                        bool sbOk = _singbox.StartAdBlockOnly(_baseDir);
                        if (!sbOk || !_singbox.VerifyRunning(2080, 2500))
                        {
                            failureReason = "فشل تشغيل محرك التوجيه sing-box على المنفذ 2080";
                            _singbox.Stop();
                            _adBlock.Stop();
                            _goodbyeDpi.Stop();
                            return false;
                        }

                        if (!DnsManager.SetLocalDns())
                        {
                            failureReason = "تعذر تطبيق DNS المحلي على جميع واجهات الشبكة";
                            _singbox.Stop();
                            _adBlock.Stop();
                            _goodbyeDpi.Stop();
                            DnsManager.RestoreDns();
                            return false;
                        }
                        return true;
                    });
                    break;

                case AppOperationMode.VPN_ONLY:
                    success = await Task.Run(() =>
                    {
                        bool dpiOk = _goodbyeDpi.Start(_baseDir, mode: _settings.DpiMode);
                        if (!dpiOk)
                        {
                            failureReason = "فشل تشغيل محرك فك الحجب GoodbyeDPI";
                            return false;
                        }

                        if (!DnsManager.SetCustomDns(dnsServer))
                        {
                            failureReason = "تعذر تطبيق DNS المختار على جميع واجهات الشبكة";
                            _goodbyeDpi.Stop();
                            DnsManager.RestoreDns();
                            return false;
                        }
                        return true;
                    });
                    break;

                case AppOperationMode.CUSTOM_VLESS:
                    success = await Task.Run(() =>
                    {
                        if (string.IsNullOrWhiteSpace(_settings.CustomVlessUrl))
                        {
                            failureReason = "يرجى إدخال رابط خادم VLESS في الإعدادات أولاً";
                            return false;
                        }

                        bool dnsOk = _adBlock.Start(upstreamDns: dnsServer, port: 53);
                        if (!dnsOk || !_adBlock.VerifyHealth(53, 2000))
                        {
                            failureReason = "فشل فتح منفذ خادم الأسماء المحلي 53";
                            _adBlock.Stop();
                            return false;
                        }

                        bool sbOk = _singbox.StartVless(_baseDir, _settings.CustomVlessUrl, enableAdBlock: _settings.EnableAdBlock);
                        if (!sbOk || !_singbox.VerifyRunning(2080, 2500))
                        {
                            failureReason = "فشل تشغيل خادم VLESS ومحرك التوجيه sing-box";
                            _singbox.Stop();
                            _adBlock.Stop();
                            return false;
                        }

                        if (!DnsManager.SetLocalDns())
                        {
                            failureReason = "تعذر تطبيق DNS المحلي على جميع واجهات الشبكة";
                            _singbox.Stop();
                            _adBlock.Stop();
                            DnsManager.RestoreDns();
                            return false;
                        }
                        return true;
                    });
                    break;
            }
        }
        catch (Exception ex)
        {
            success = false;
            failureReason = ex.Message;
        }

        if (success)
        {
            _connectedTime = DateTime.UtcNow;
            _currentState = VpnState.CONNECTED;
            _statsTimer?.Start();
            WatchdogService.StartWatchdog(_singbox?.OwnedProcess, _usque?.OwnedProcess, _goodbyeDpi?.OwnedProcess);
            if (_settings.SelectedMode == AppOperationMode.WARP_AND_ADBLOCK)
            {
                _lastWarpLiveSwitchUtc = DateTime.UtcNow;
                StartWarpHealthMonitor();
            }
        }
        else
        {
            await StopConnectionAsync();
            _currentState = VpnState.DISCONNECTED;
            if (!string.IsNullOrEmpty(failureReason))
            {
                MessageBox.Show(this, failureReason, "خطأ في بدء الاتصال", MessageBoxButton.OK, MessageBoxImage.Warning);
            }
        }

        UpdateStatusUI();
    }

    private void ResetActiveWarpState()
    {
        _activeWarpLocation = null;
        _activeWarpProtocolLabel = "";
        _activeWarpIsMasque = false;
        _activeWarpMasqueHttp2 = false;
        _activeWarpEndpointHost = "";
        _activeWarpEndpointPort = 0;
        _activeWarpLatencyMs = 0;
        _lastWarpEndpointStatusKey = null;
        _lastWarpEndpointStatusCandidate = null;
    }

    private void CancelWarpOptimization()
    {
        try { _warpOptimizeCts?.Cancel(); } catch { }
    }

    private Task<(bool Success, string? ErrorMessage)> StartWarpConnectionAsync(bool withAdBlock, WarpPathCandidate? preferredTarget = null)
    {
        return Task.Run(async () =>
        {
            string protocol = _settings.WarpProtocol ?? "Auto";

            if (preferredTarget != null)
            {
                if (preferredTarget.IsMasque)
                {
                    var primaryMasque = await TryConnectWarpViaMasqueAsync(withAdBlock, useHttp2: preferredTarget.MasqueUseHttp2).ConfigureAwait(false);
                    if (primaryMasque.Success) return primaryMasque;

                    var altMasque = await TryConnectWarpViaMasqueAsync(withAdBlock, useHttp2: !preferredTarget.MasqueUseHttp2).ConfigureAwait(false);
                    if (altMasque.Success) return altMasque;

                    if (string.Equals(protocol, "MASQUE", StringComparison.OrdinalIgnoreCase))
                    {
                        return (false, LocalizationManager.Get("WarpConnectFailed", _settings.Language));
                    }

                    return await TryConnectWarpViaWireGuardAsync(withAdBlock).ConfigureAwait(false);
                }
                else
                {
                    var preferredWg = await TryConnectWarpViaWireGuardAsync(withAdBlock, preferredTarget.Host, preferredTarget.Port, skipPreflight: true).ConfigureAwait(false);
                    if (preferredWg.Success) return preferredWg;

                    if (string.Equals(protocol, "WireGuard", StringComparison.OrdinalIgnoreCase))
                    {
                        return (false, LocalizationManager.Get("WarpConnectFailed", _settings.Language));
                    }
                    // Fall through to standard MASQUE path in Auto mode
                }
            }

            if (string.Equals(protocol, "WireGuard", StringComparison.OrdinalIgnoreCase))
            {
                return await TryConnectWarpViaWireGuardAsync(withAdBlock).ConfigureAwait(false);
            }

            // Official-style MASQUE path: HTTP/3 over QUIC (443) first, then HTTP/2 over TCP+TLS (443)
            var h3 = await TryConnectWarpViaMasqueAsync(withAdBlock, useHttp2: false).ConfigureAwait(false);
            if (h3.Success) return h3;

            AppLogger.Warn($"[WARP] MASQUE HTTP/3 attempt failed ({h3.ErrorMessage}), trying HTTP/2 fallback...");
            var h2 = await TryConnectWarpViaMasqueAsync(withAdBlock, useHttp2: true).ConfigureAwait(false);
            if (h2.Success) return h2;

            if (string.Equals(protocol, "MASQUE", StringComparison.OrdinalIgnoreCase))
            {
                return (false, LocalizationManager.Get("WarpConnectFailed", _settings.Language));
            }

            AppLogger.Warn($"[WARP] MASQUE HTTP/2 fallback failed ({h2.ErrorMessage}), falling back to WireGuard...");
            return await TryConnectWarpViaWireGuardAsync(withAdBlock).ConfigureAwait(false);
        });
    }

    private async Task<(bool Success, string? ErrorMessage)> TryConnectWarpViaMasqueAsync(bool withAdBlock, bool useHttp2)
    {
        try
        {
            var verify = await _usque.StartAndVerifyAsync(_baseDir, useHttp2: useHttp2, timeoutMs: 6500, measureSpeed: false).ConfigureAwait(false);
            if (!verify.Success)
            {
                _usque.Stop();
                return (false, verify.ErrorMessage);
            }

            _activeWarpLocation = verify.Location;
            _activeWarpProtocolLabel = useHttp2 ? "MASQUE HTTP/2" : "MASQUE HTTP/3";
            _activeWarpIsMasque = true;
            _activeWarpMasqueHttp2 = useHttp2;
            _activeWarpEndpointHost = _usque.EndpointHost;
            _activeWarpEndpointPort = 443;
            _activeWarpLatencyMs = verify.LatencyMs;

            var (ok, err) = await FinalizeWarpTunnelAsync(
                withAdBlock: withAdBlock,
                adBlockUpstreamSocksPort: _usque.ListenPort,
                startSingbox: () => _singbox.StartWarpViaSocks(_baseDir, _usque.ListenPort, _usque.EndpointHost, enableAdBlock: withAdBlock)
            ).ConfigureAwait(false);

            if (!ok)
            {
                _usque.Stop();
                ResetActiveWarpState();
            }
            return (ok, err);
        }
        catch (Exception ex)
        {
            _usque.Stop();
            ResetActiveWarpState();
            return (false, ex.Message);
        }
    }

    private async Task<(bool Success, string? ErrorMessage)> TryConnectWarpViaWireGuardAsync(
        bool withAdBlock,
        string? endpointHostOverride = null,
        int? endpointPortOverride = null,
        bool skipPreflight = false)
    {
        try
        {
            string targetHost = !string.IsNullOrWhiteSpace(endpointHostOverride) ? endpointHostOverride : _settings.WarpEndpointHost;
            int targetPort = (endpointPortOverride.HasValue && endpointPortOverride.Value > 0) ? endpointPortOverride.Value : _settings.WarpEndpointPort;

            var warpConfig = await WarpManager.GetOrRegisterConfigAsync(targetHost, targetPort, _baseDir).ConfigureAwait(false);
            warpConfig.EndpointHost = targetHost;
            warpConfig.EndpointPort = targetPort;

            WarpConnectivityResult? preflight = null;
            if (!skipPreflight)
            {
                preflight = await _singbox.VerifyWarpEndpointConnectivityAsync(_baseDir, warpConfig, timeoutMs: 5500, measureSpeed: false).ConfigureAwait(false);
                if (!preflight.Success)
                {
                    AppLogger.Warn($"[WARP] Endpoint preflight check failed for {warpConfig.EndpointHost}:{warpConfig.EndpointPort}: {preflight.ErrorMessage}");
                    return (false, LocalizationManager.Get("WarpConnectFailed", _settings.Language));
                }
            }

            _activeWarpLocation = preflight?.Location;
            _activeWarpProtocolLabel = "WireGuard";
            _activeWarpIsMasque = false;
            _activeWarpMasqueHttp2 = false;
            _activeWarpEndpointHost = warpConfig.EndpointHost;
            _activeWarpEndpointPort = warpConfig.EndpointPort;
            _activeWarpLatencyMs = preflight?.LatencyMs ?? 0;

            var (ok, err) = await FinalizeWarpTunnelAsync(
                withAdBlock: withAdBlock,
                adBlockUpstreamSocksPort: withAdBlock ? 2080 : null,
                startSingbox: () => _singbox.StartWarp(_baseDir, warpConfig, enableAdBlock: withAdBlock)
            ).ConfigureAwait(false);

            if (!ok)
            {
                ResetActiveWarpState();
            }
            return (ok, err);
        }
        catch (Exception ex)
        {
            ResetActiveWarpState();
            return (false, ex.Message);
        }
    }

    private async Task<(bool Success, string? ErrorMessage)> FinalizeWarpTunnelAsync(
        bool withAdBlock,
        int? adBlockUpstreamSocksPort,
        Func<bool> startSingbox)
    {
        if (withAdBlock)
        {
            bool dnsOk = _adBlock.Start(upstreamDns: "1.1.1.1", port: 53, upstreamSocksPort: adBlockUpstreamSocksPort);
            if (!dnsOk || !_adBlock.VerifyHealth(53, 2000))
            {
                _adBlock.Stop();
                return (false, "فشل فتح منفذ خادم الأسماء المحلي 53");
            }
        }

        bool sbOk = startSingbox();
        bool warpReady = sbOk && _singbox.VerifyRunning(2080, 2500) && _singbox.VerifyTunRunning(5000);
        if (!warpReady)
        {
            string err = string.IsNullOrWhiteSpace(_singbox.WarpStartupError)
                ? "لم يبدأ نفق WARP (TUN) بنجاح. تحقق من صلاحيات التطبيق وتعريف Wintun وسجل sing-box."
                : $"فشل بدء نفق WARP: {_singbox.WarpStartupError}";
            _singbox.Stop();
            if (withAdBlock) _adBlock.Stop();
            return (false, err);
        }

        var liveCheck = await _singbox.ProbeWarpThroughRunningProxyAsync(2080, 4500, measureSpeed: false).ConfigureAwait(false);
        if (!liveCheck.Success)
        {
            AppLogger.Warn($"[WARP] Live tunnel traffic check failed: {liveCheck.ErrorMessage}");
            _singbox.Stop();
            if (withAdBlock) _adBlock.Stop();
            return (false, LocalizationManager.Get("WarpConnectFailed", _settings.Language));
        }

        _activeWarpLocation ??= liveCheck.Location;
        if (liveCheck.LatencyMs > 0 && (_activeWarpLatencyMs <= 0 || liveCheck.LatencyMs < _activeWarpLatencyMs))
        {
            _activeWarpLatencyMs = liveCheck.LatencyMs;
        }
        if (_activeWarpLocation != null)
        {
            AppLogger.Info($"[WARP] Connected via {_activeWarpLocation.FormatDisplay(_settings.Language)} ({_activeWarpProtocolLabel})");
        }

        if (withAdBlock)
        {
            if (!DnsManager.SetLocalDns())
            {
                _singbox.Stop();
                _adBlock.Stop();
                DnsManager.RestoreDns();
                return (false, "تعذر تطبيق DNS المحلي على جميع واجهات الشبكة");
            }
        }
        else if (!DnsManager.SetCustomDns("1.1.1.1", secondaryDns: null, includeIpv6: SingboxManager.IsIpv6Supported()))
        {
            _singbox.Stop();
            DnsManager.RestoreDns();
            return (false, "تعذر تطبيق DNS المختار على جميع واجهات الشبكة");
        }

        return (true, null);
    }

    private void StartWarpHealthMonitor()
    {
        StopWarpHealthMonitor();
        var cts = new CancellationTokenSource();
        _warpMonitorCts = cts;

        _ = Task.Run(async () =>
        {
            int tick = 0;
            try
            {
                while (!cts.IsCancellationRequested)
                {
                    await Task.Delay(4000, cts.Token).ConfigureAwait(false);
                    if (cts.IsCancellationRequested) break;

                    if (_currentState != VpnState.CONNECTED ||
                        _settings.SelectedMode != AppOperationMode.WARP_AND_ADBLOCK ||
                        _isOptimizingWarp ||
                        _isSwitchingWarp ||
                        _isReconnectingWarp)
                    {
                        continue;
                    }

                    bool processDead = !_singbox.IsRunning || (_activeWarpIsMasque && !_usque.IsRunning);
                    if (processDead)
                    {
                        AppLogger.Warn("[WARP] Managed tunnel process exited unexpectedly; starting leak-protected recovery...");
                        await RecoverWarpTunnelAsync(cts.Token).ConfigureAwait(false);
                        tick = 0;
                        continue;
                    }

                    tick++;
                    if (tick % 5 == 0)
                    {
                        var probe = await _singbox.ProbeWarpThroughRunningProxyAsync(2080, timeoutMs: 4000, measureSpeed: false).ConfigureAwait(false);
                        if (probe.Success || cts.IsCancellationRequested) continue;
                        if (_currentState != VpnState.CONNECTED || _isOptimizingWarp || _isSwitchingWarp || _isReconnectingWarp) continue;

                        await Task.Delay(2000, cts.Token).ConfigureAwait(false);
                        if (cts.IsCancellationRequested || _currentState != VpnState.CONNECTED || _isOptimizingWarp || _isSwitchingWarp || _isReconnectingWarp) continue;

                        var confirm = await _singbox.ProbeWarpThroughRunningProxyAsync(2080, timeoutMs: 4000, measureSpeed: false).ConfigureAwait(false);
                        if (!confirm.Success && !cts.IsCancellationRequested &&
                            _currentState == VpnState.CONNECTED && !_isOptimizingWarp && !_isSwitchingWarp && !_isReconnectingWarp)
                        {
                            AppLogger.Warn($"[WARP] Live tunnel health check failed ({confirm.ErrorMessage}); starting leak-protected recovery...");
                            await RecoverWarpTunnelAsync(cts.Token).ConfigureAwait(false);
                            tick = 0;
                        }
                    }
                }
            }
            catch (OperationCanceledException) { }
            catch (Exception ex)
            {
                AppLogger.Warn($"[WARP] Health monitor stopped: {ex.Message}");
            }
        }, cts.Token);
    }

    private void StopWarpHealthMonitor()
    {
        var cts = Interlocked.Exchange(ref _warpMonitorCts, null);
        if (cts != null)
        {
            try { cts.Cancel(); } catch { }
            try { cts.Dispose(); } catch { }
        }
        _isReconnectingWarp = false;
    }

    private async Task RecoverWarpTunnelAsync(CancellationToken ct)
    {
        if (_isReconnectingWarp || ct.IsCancellationRequested) return;
        _isReconnectingWarp = true;

        bool prevWasMasque = _activeWarpIsMasque;
        bool prevMasqueHttp2 = _activeWarpMasqueHttp2;
        string prevHost = string.IsNullOrWhiteSpace(_activeWarpEndpointHost) ? _settings.WarpEndpointHost : _activeWarpEndpointHost;
        int prevPort = _activeWarpEndpointPort > 0 ? _activeWarpEndpointPort : _settings.WarpEndpointPort;
        bool withAdBlock = _settings.WarpEnableAdBlock;

        try
        {
            _currentState = VpnState.RECONNECTING;
            await Dispatcher.InvokeAsync(UpdateStatusUI);

            WatchdogService.StopWatchdog();

            // Engage leak guard immediately before stopping or probing anything.
            if (!_singbox.IsRunning || !await _singbox.SetWarpLeakGuardBlockedAsync(true).ConfigureAwait(false))
            {
                _singbox.StartWarpLeakGuard(_baseDir);
            }

            int[] retryDelaysMs = { 1000, 3000, 5000 };
            bool recovered = false;

            for (int attempt = 0; attempt < retryDelaysMs.Length && !ct.IsCancellationRequested; attempt++)
            {
                await Task.Delay(retryDelaysMs[attempt], ct).ConfigureAwait(false);
                if (ct.IsCancellationRequested) return;

                _usque.Stop();
                if (withAdBlock) _adBlock.Stop();

                AppLogger.Info($"[WARP] Auto-reconnect attempt {attempt + 1}/{retryDelaysMs.Length}...");

                bool ok = false;
                if (attempt == 0)
                {
                    if (prevWasMasque)
                    {
                        var r = await TryConnectWarpViaMasqueAsync(withAdBlock, useHttp2: prevMasqueHttp2).ConfigureAwait(false);
                        ok = r.Success;
                    }
                    else if (!string.IsNullOrWhiteSpace(prevHost) && prevPort > 0)
                    {
                        var r = await TryConnectWarpViaWireGuardAsync(withAdBlock, prevHost, prevPort, skipPreflight: false).ConfigureAwait(false);
                        ok = r.Success;
                    }
                }

                if (!ok && !ct.IsCancellationRequested)
                {
                    if (!_singbox.IsRunning || !_singbox.IsLeakGuardActive)
                    {
                        _singbox.StartWarpLeakGuard(_baseDir);
                    }
                    var fallback = await StartWarpConnectionAsync(withAdBlock).ConfigureAwait(false);
                    ok = fallback.Success;
                }

                if (ok)
                {
                    recovered = true;
                    break;
                }

                // Keep Ubour-tun in leak-guard state between retries if FinalizeWarpTunnelAsync stopped sing-box.
                if (!ct.IsCancellationRequested && (!_singbox.IsRunning || !_singbox.IsLeakGuardActive))
                {
                    _singbox.StartWarpLeakGuard(_baseDir);
                }
            }

            if (ct.IsCancellationRequested) return;

            if (recovered)
            {
                _lastWarpLiveSwitchUtc = DateTime.UtcNow;
                _currentState = VpnState.CONNECTED;
                WatchdogService.StartWatchdog(_singbox?.OwnedProcess, _usque?.OwnedProcess, _goodbyeDpi?.OwnedProcess);
                AppLogger.Info("[WARP] Tunnel recovered automatically.");
                await Dispatcher.InvokeAsync(UpdateStatusUI);
            }
            else
            {
                AppLogger.Error("[WARP] Auto-reconnect exhausted all attempts; restoring normal network and notifying user.");
                await Dispatcher.InvokeAsync(async () =>
                {
                    StopWarpHealthMonitor();
                    await StopConnectionAsync();
                    string lang = _settings.Language;
                    string title = LocalizationManager.Get("WarpReconnectFailedTitle", lang);
                    string body = LocalizationManager.Get("WarpReconnectFailedBody", lang);
                    if (_notifyIcon != null)
                    {
                        _notifyIcon.ShowBalloonTip(4000, title, body, System.Windows.Forms.ToolTipIcon.Warning);
                    }
                    MessageBox.Show(this, body, title, MessageBoxButton.OK, MessageBoxImage.Warning);
                });
            }
        }
        catch (OperationCanceledException) { }
        catch (Exception ex)
        {
            AppLogger.Error($"[WARP] Auto-reconnect error: {ex.Message}");
        }
        finally
        {
            _isReconnectingWarp = false;
        }
    }

    private async Task StopConnectionAsync()
    {
        CancelWarpOptimization();
        StopWarpHealthMonitor();
        _currentState = VpnState.DISCONNECTING;
        UpdateStatusUI();

        _statsTimer?.Stop();
        ResetActiveWarpState();
        WatchdogService.StopWatchdog();
        await Task.Run(() =>
        {
            App.CleanupSession(_goodbyeDpi, _singbox, _adBlock, _usque);
        });

        _currentState = VpnState.DISCONNECTED;
        UpdateStatusUI();
    }

    private void Window_MouseLeftButtonDown(object sender, MouseButtonEventArgs e)
    {
        if (e.ButtonState == MouseButtonState.Pressed)
        {
            try { DragMove(); } catch { }
        }
    }

    private void BtnLang_Click(object sender, RoutedEventArgs e)
    {
        string newLang = _settings.Language == "ar" ? "en" : "ar";
        ApplyLanguage(newLang);
    }

    private void BtnTheme_Click(object sender, RoutedEventArgs e)
    {
        string newTheme = _settings.Theme == "dark" ? "light" : "dark";
        ApplyTheme(newTheme);
    }

    private void BtnSettings_Click(object sender, RoutedEventArgs e)
    {
        // Populate controls with current settings
        foreach (ComboBoxItem item in CmbLanguage.Items)
        {
            if (item.Tag?.ToString() == _settings.Language)
            {
                CmbLanguage.SelectedItem = item;
                break;
            }
        }

        foreach (ComboBoxItem item in CmbTheme.Items)
        {
            if (item.Tag?.ToString() == _settings.Theme)
            {
                CmbTheme.SelectedItem = item;
                break;
            }
        }

        foreach (ComboBoxItem item in CmbDns.Items)
        {
            if (item.Tag?.ToString() == _settings.SelectedDns)
            {
                CmbDns.SelectedItem = item;
                break;
            }
        }

        TxtVlessUrl.Text = _settings.CustomVlessUrl ?? "";
        SettingsOverlay.Visibility = Visibility.Visible;
    }

    private void BtnCloseSettings_Click(object sender, RoutedEventArgs e)
    {
        if (CmbDns.SelectedItem is ComboBoxItem dnsItem && dnsItem.Tag != null)
        {
            _settings.SelectedDns = dnsItem.Tag.ToString()!;
        }
        _settings.CustomVlessUrl = TxtVlessUrl.Text.Trim();
        _settings.Save();

        SettingsOverlay.Visibility = Visibility.Collapsed;
    }

    private void CmbLanguage_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (_settings == null || RootGrid == null) return;
        if (CmbLanguage.SelectedItem is ComboBoxItem item && item.Tag != null)
        {
            string lang = item.Tag.ToString()!;
            if (lang != _settings.Language) ApplyLanguage(lang);
        }
    }

    private void CmbTheme_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (_settings == null || RootGrid == null) return;
        if (CmbTheme.SelectedItem is ComboBoxItem item && item.Tag != null)
        {
            string theme = item.Tag.ToString()!;
            if (theme != _settings.Theme) ApplyTheme(theme);
        }
    }

    

    

    

    

    

    private void SetupTrayIcon()
    {
        try
        {
            string icoPath = Path.Combine(_baseDir, "app.ico");
            System.Drawing.Icon? icon = null;
            if (File.Exists(icoPath))
            {
                icon = new System.Drawing.Icon(icoPath);
            }
            else
            {
                var streamInfo = Application.GetResourceStream(new Uri("pack://application:,,,/Ubour;component/app.ico"));
                if (streamInfo != null)
                {
                    icon = new System.Drawing.Icon(streamInfo.Stream);
                }
            }

            _notifyIcon = new System.Windows.Forms.NotifyIcon
            {
                Icon = icon ?? System.Drawing.SystemIcons.Shield,
                Text = "عبور | Ubour",
                Visible = true
            };

            _notifyIcon.DoubleClick += (s, e) => RestoreFromTray();
            _notifyIcon.Click += (s, e) =>
            {
                if (e is System.Windows.Forms.MouseEventArgs me && me.Button == System.Windows.Forms.MouseButtons.Left)
                {
                    RestoreFromTray();
                }
            };

            UpdateTrayContextMenu();
        }
        catch { }
    }

    private void UpdateTrayContextMenu()
    {
        if (_notifyIcon == null) return;
        string lang = _settings?.Language ?? "ar";

        var contextMenu = new System.Windows.Forms.ContextMenuStrip();

        var showItem = new System.Windows.Forms.ToolStripMenuItem(LocalizationManager.Get("TrayShow", lang));
        showItem.Click += (s, e) => RestoreFromTray();
        showItem.Font = new System.Drawing.Font(showItem.Font, System.Drawing.FontStyle.Bold);
        contextMenu.Items.Add(showItem);

        contextMenu.Items.Add(new System.Windows.Forms.ToolStripSeparator());

        var disconnectItem = new System.Windows.Forms.ToolStripMenuItem(LocalizationManager.Get("TrayDisconnect", lang));
        disconnectItem.Click += async (s, e) =>
        {
            await StopConnectionAsync();
        };
        contextMenu.Items.Add(disconnectItem);

        contextMenu.Items.Add(new System.Windows.Forms.ToolStripSeparator());

        var exitItem = new System.Windows.Forms.ToolStripMenuItem(LocalizationManager.Get("TrayExit", lang));
        exitItem.Click += (s, e) => ExitApplicationCompletely();
        contextMenu.Items.Add(exitItem);

        _notifyIcon.ContextMenuStrip = contextMenu;
    }

    private void MinimizeToTray()
    {
        Hide();
        ShowInTaskbar = false;

        if (_notifyIcon != null)
        {
            _notifyIcon.Visible = true;
            string lang = _settings.Language;
            string title = LocalizationManager.Get("TrayMinimizedTitle", lang);
            string msg = LocalizationManager.Get("TrayMinimizedMsg", lang);
            _notifyIcon.ShowBalloonTip(2500, title, msg, System.Windows.Forms.ToolTipIcon.Info);
        }
    }

    private void RestoreFromTray()
    {
        Show();
        ShowInTaskbar = true;
        WindowState = WindowState.Normal;
        ApplyWorkAreaBounds(recenter: false);
        Activate();
        Focus();
    }

    protected override void OnClosing(CancelEventArgs e)
    {
        ExitApplicationCompletely();
        base.OnClosing(e);
    }

    private void BtnMinimize_Click(object sender, RoutedEventArgs e)
    {
        MinimizeToTray();
    }

    private void BtnClose_Click(object sender, RoutedEventArgs e)
    {
        ExitApplicationCompletely();
    }

    private void ExitApplicationCompletely()
    {
        if (Interlocked.Exchange(ref _isExiting, 1) == 1) return;

        CancelWarpOptimization();
        StopWarpHealthMonitor();
        try { _statsTimer?.Stop(); } catch { }
        try { _uiLogFlushTimer?.Stop(); } catch { }
        ResetActiveWarpState();

        try
        {
            if (_notifyIcon != null)
            {
                _notifyIcon.Visible = false;
                _notifyIcon.Dispose();
                _notifyIcon = null;
            }
        }
        catch { }

        try
        {
            Hide();
        }
        catch { }

        App.CleanupSession(_goodbyeDpi, _singbox, _adBlock, _usque);

        try
        {
            System.Windows.Application.Current.Shutdown();
        }
        catch { }

        Environment.Exit(0);
    }

    private void SetupLogsListener()
    {
        _uiLogFlushTimer = new DispatcherTimer(DispatcherPriority.Background, Dispatcher)
        {
            Interval = TimeSpan.FromMilliseconds(150)
        };
        _uiLogFlushTimer.Tick += (_, _) => FlushPendingUiLogs();

        AppLogger.OnLogAdded += (line) =>
        {
            if (_isExiting != 0 || !_isLogsOverlayVisibleSnapshot) return;
            lock (_uiLogLock)
            {
                if (_pendingUiLogLines.Count >= 500)
                {
                    _pendingUiLogLines.Dequeue();
                }
                _pendingUiLogLines.Enqueue(line);
            }
        };
    }

    private volatile bool _isLogsOverlayVisibleSnapshot;

    private void FlushPendingUiLogs()
    {
        if (LogsOverlay == null || LogsOverlay.Visibility != Visibility.Visible) return;

        string chunk;
        lock (_uiLogLock)
        {
            if (_pendingUiLogLines.Count == 0) return;
            var sb = new System.Text.StringBuilder();
            while (_pendingUiLogLines.Count > 0)
            {
                sb.AppendLine(_pendingUiLogLines.Dequeue());
            }
            chunk = sb.ToString();
        }

        TxtLogs.AppendText(chunk);
        if (TxtLogs.Text.Length > MaxUiLogChars)
        {
            TxtLogs.Text = TxtLogs.Text[^MaxUiLogChars..];
        }
        TxtLogs.ScrollToEnd();
    }

    private void BtnLogs_Click(object sender, MouseButtonEventArgs e)
    {
        lock (_uiLogLock)
        {
            _pendingUiLogLines.Clear();
        }
        string all = AppLogger.GetAllLogs();
        TxtLogs.Text = all.Length > MaxUiLogChars ? all[^MaxUiLogChars..] : all;
        LogsOverlay.Visibility = Visibility.Visible;
        _isLogsOverlayVisibleSnapshot = true;
        _uiLogFlushTimer?.Start();
        Dispatcher.BeginInvoke(DispatcherPriority.Loaded, () =>
        {
            TxtLogs.CaretIndex = TxtLogs.Text.Length;
            TxtLogs.ScrollToEnd();
        });
    }

    private void BtnCloseLogs_Click(object sender, MouseButtonEventArgs e)
    {
        _isLogsOverlayVisibleSnapshot = false;
        _uiLogFlushTimer?.Stop();
        lock (_uiLogLock)
        {
            _pendingUiLogLines.Clear();
        }
        LogsOverlay.Visibility = Visibility.Collapsed;
    }

    private void BtnCopyLogs_Click(object sender, RoutedEventArgs e)
    {
        try
        {
            Clipboard.SetText(AppLogger.GetAllLogs());
            MessageBox.Show(this, "تم نسخ السجل بالكامل إلى الحافظة بنجاح.", "نسخ السجل", MessageBoxButton.OK, MessageBoxImage.Information);
        }
        catch (Exception ex)
        {
            MessageBox.Show(this, $"فشل النسخ: {ex.Message}", "خطأ", MessageBoxButton.OK, MessageBoxImage.Error);
        }
    }

    private void BtnSaveLogs_Click(object sender, RoutedEventArgs e)
    {
        try
        {
            var sfd = new Microsoft.Win32.SaveFileDialog
            {
                Filter = "Log Files (*.txt)|*.txt|All Files (*.*)|*.*",
                FileName = $"Ubour_Debug_{DateTime.Now:yyyyMMdd_HHmmss}.txt"
            };

            if (sfd.ShowDialog() == true)
            {
                AppLogger.SaveToFile(sfd.FileName);
                MessageBox.Show(this, "تم حفظ ملف السجل بنجاح.", "حفظ السجل", MessageBoxButton.OK, MessageBoxImage.Information);
            }
        }
        catch (Exception ex)
        {
            MessageBox.Show(this, $"فشل الحفظ: {ex.Message}", "خطأ", MessageBoxButton.OK, MessageBoxImage.Error);
        }
    }

    private void BtnClearLogs_Click(object sender, RoutedEventArgs e)
    {
        lock (_uiLogLock)
        {
            _pendingUiLogLines.Clear();
        }
        AppLogger.Clear();
        TxtLogs.Clear();
    }

    private string _latestDownloadUrl = UpdateManager.ReleasesPageUrl;

    private async void BtnCheckUpdate_Click(object sender, RoutedEventArgs e)
    {
        try
        {
            BtnCheckUpdate.IsEnabled = false;
            TxtUpdateStatus.Visibility = Visibility.Visible;
            TxtUpdateStatus.Foreground = new SolidColorBrush((Color)ColorConverter.ConvertFromString("#38BDF8")!);
            TxtUpdateStatus.Text = LocalizationManager.Get("UpdateChecking", _settings.Language);
            BtnDownloadUpdate.Visibility = Visibility.Collapsed;

            var info = await UpdateManager.CheckForUpdatesAsync();

            if (info.HasUpdate)
            {
                TxtUpdateStatus.Foreground = new SolidColorBrush((Color)ColorConverter.ConvertFromString("#10B981")!);
                TxtUpdateStatus.Text = $"{LocalizationManager.Get("UpdateAvailable", _settings.Language)} v{info.LatestVersion}";
                _latestDownloadUrl = Environment.Is64BitOperatingSystem && !string.IsNullOrEmpty(info.DownloadUrlX64)
                    ? info.DownloadUrlX64
                    : (!string.IsNullOrEmpty(info.DownloadUrlX86) ? info.DownloadUrlX86 : info.ReleaseUrl);
                BtnDownloadUpdate.Visibility = Visibility.Visible;
            }
            else if (string.IsNullOrEmpty(info.ErrorMessage))
            {
                TxtUpdateStatus.Foreground = new SolidColorBrush((Color)ColorConverter.ConvertFromString("#10B981")!);
                TxtUpdateStatus.Text = $"{LocalizationManager.Get("UpdateUpToDate", _settings.Language)} (v{UpdateManager.CurrentVersion})";
                BtnDownloadUpdate.Visibility = Visibility.Collapsed;
            }
            else
            {
                TxtUpdateStatus.Foreground = new SolidColorBrush((Color)ColorConverter.ConvertFromString("#EF4444")!);
                TxtUpdateStatus.Text = LocalizationManager.Get("UpdateError", _settings.Language);
                BtnDownloadUpdate.Visibility = Visibility.Collapsed;
            }
        }
        catch (Exception ex)
        {
            TxtUpdateStatus.Foreground = new SolidColorBrush((Color)ColorConverter.ConvertFromString("#EF4444")!);
            TxtUpdateStatus.Text = LocalizationManager.Get("UpdateError", _settings.Language);
            BtnDownloadUpdate.Visibility = Visibility.Collapsed;
            AppLogger.Error($"Check update failed: {ex.Message}");
        }
        finally
        {
            BtnCheckUpdate.IsEnabled = true;
        }
    }

    private void BtnDownloadUpdate_Click(object sender, RoutedEventArgs e)
    {
        try
        {
            string url = string.IsNullOrWhiteSpace(_latestDownloadUrl) ? UpdateManager.ReleasesPageUrl : _latestDownloadUrl;
            Process.Start(new ProcessStartInfo
            {
                FileName = url,
                UseShellExecute = true
            });
        }
        catch (Exception ex)
        {
            AppLogger.Error($"Failed to open download url: {ex.Message}");
        }
    }

}
