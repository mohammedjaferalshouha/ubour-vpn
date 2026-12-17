using System.Collections.Generic;
using Ubour.Services;
using Xunit;

namespace Ubour.Tests;

public class WarpFastestSelectorTests
{
    [Fact]
    public void SelectBestCandidate_BalancesLatencyAndSpeedAcrossMasqueAndWireGuard()
    {
        var masque = new WarpPathCandidate
        {
            IsMasque = true,
            MasqueUseHttp2 = false,
            Host = "162.159.198.2",
            Port = 443,
            LatencyMs = 240,
            DownloadMbps = 12.0
        };
        var wireGuard = new WarpPathCandidate
        {
            IsMasque = false,
            Host = "162.159.195.1",
            Port = 4500,
            LatencyMs = 65,
            DownloadMbps = 38.0
        };

        var best = WarpFastestSelector.SelectBestCandidate(new[] { masque, wireGuard });
        Assert.NotNull(best);
        Assert.False(best!.IsMasque);
        Assert.Equal("162.159.195.1", best.Host);
        Assert.Equal(4500, best.Port);
    }

    [Fact]
    public void SelectBestCandidate_PrefersMasqueWhenMasqueIsFaster()
    {
        var masque = new WarpPathCandidate
        {
            IsMasque = true,
            MasqueUseHttp2 = false,
            Host = "162.159.198.2",
            Port = 443,
            LatencyMs = 58,
            DownloadMbps = 52.0
        };
        var wireGuard = new WarpPathCandidate
        {
            IsMasque = false,
            Host = "188.114.97.1",
            Port = 500,
            LatencyMs = 190,
            DownloadMbps = 10.0
        };

        var best = WarpFastestSelector.SelectBestCandidate(new[] { wireGuard, masque });
        Assert.NotNull(best);
        Assert.True(best!.IsMasque);
        Assert.False(best.MasqueUseHttp2);
    }

    [Fact]
    public void SelectBestCandidate_PrefersSpeedVerifiedCandidateOverUnverified()
    {
        var unverified = new WarpPathCandidate
        {
            IsMasque = false,
            Host = "162.159.195.1",
            Port = 4500,
            LatencyMs = 40,
            DownloadMbps = 0
        };
        var verified = new WarpPathCandidate
        {
            IsMasque = false,
            Host = "188.114.97.1",
            Port = 1701,
            LatencyMs = 85,
            DownloadMbps = 25.0
        };

        var best = WarpFastestSelector.SelectBestCandidate(new[] { unverified, verified });
        Assert.NotNull(best);
        Assert.Equal("188.114.97.1", best!.Host);
    }

    [Fact]
    public void EvaluateSwitch_WhenSameEndpointWins_ReturnsAlreadyFastest()
    {
        var current = new WarpPathCandidate
        {
            IsMasque = false,
            Host = "162.159.195.1",
            Port = 4500,
            LatencyMs = 70,
            DownloadMbps = 32.0
        };
        var same = new WarpPathCandidate
        {
            IsMasque = false,
            Host = "162.159.195.1",
            Port = 4500,
            LatencyMs = 60,
            DownloadMbps = 36.0
        };

        var decision = WarpFastestSelector.EvaluateSwitch(current, new[] { same });
        Assert.Equal(WarpSwitchAction.AlreadyFastest, decision.Action);
    }

    [Fact]
    public void EvaluateSwitch_WhenImprovementIsMinorJitter_DoesNotDisruptConnection()
    {
        var current = new WarpPathCandidate
        {
            IsMasque = false,
            Host = "162.159.195.1",
            Port = 4500,
            LatencyMs = 75,
            DownloadMbps = 28.0
        };
        var marginallyBetter = new WarpPathCandidate
        {
            IsMasque = false,
            Host = "188.114.97.1",
            Port = 500,
            LatencyMs = 69,
            DownloadMbps = 29.0
        };

        var decision = WarpFastestSelector.EvaluateSwitch(current, new[] { marginallyBetter });
        Assert.Equal(WarpSwitchAction.AlreadyFastest, decision.Action);
        Assert.Equal("162.159.195.1", decision.Target!.Host);
    }

    [Fact]
    public void EvaluateSwitch_WhenCurrentLatencyDegradesSignificantly_SwitchesToFasterEndpoint()
    {
        var degradedCurrent = new WarpPathCandidate
        {
            IsMasque = false,
            Host = "162.159.195.1",
            Port = 4500,
            LatencyMs = 380,
            DownloadMbps = 4.0
        };
        var fasterAlt = new WarpPathCandidate
        {
            IsMasque = false,
            Host = "188.114.97.1",
            Port = 1701,
            LatencyMs = 72,
            DownloadMbps = 34.0
        };

        var decision = WarpFastestSelector.EvaluateSwitch(degradedCurrent, new[] { fasterAlt });
        Assert.Equal(WarpSwitchAction.SwitchToTarget, decision.Action);
        Assert.Equal("188.114.97.1", decision.Target!.Host);
        Assert.Equal(1701, decision.Target.Port);
    }

    [Fact]
    public void EvaluateSwitch_WhenCurrentSpeedIsThrottled_SwitchesToFasterThroughputEndpoint()
    {
        var throttledCurrent = new WarpPathCandidate
        {
            IsMasque = true,
            MasqueUseHttp2 = false,
            Host = "162.159.198.2",
            Port = 443,
            LatencyMs = 90,
            DownloadMbps = 2.5
        };
        var fastWireGuard = new WarpPathCandidate
        {
            IsMasque = false,
            Host = "162.159.195.1",
            Port = 4500,
            LatencyMs = 95,
            DownloadMbps = 36.0
        };

        var decision = WarpFastestSelector.EvaluateSwitch(throttledCurrent, new[] { fastWireGuard });
        Assert.Equal(WarpSwitchAction.SwitchToTarget, decision.Action);
        Assert.False(decision.Target!.IsMasque);
        Assert.Equal("162.159.195.1", decision.Target.Host);
    }

    [Fact]
    public void EvaluateSwitch_WhenCurrentTunnelIsUnresponsive_SwitchesImmediately()
    {
        var workingAlt = new WarpPathCandidate
        {
            IsMasque = false,
            Host = "188.114.96.1",
            Port = 4500,
            LatencyMs = 110,
            DownloadMbps = 18.0
        };

        var decision = WarpFastestSelector.EvaluateSwitch(currentMeasured: null, new[] { workingAlt });
        Assert.Equal(WarpSwitchAction.SwitchToTarget, decision.Action);
        Assert.Equal("188.114.96.1", decision.Target!.Host);
    }

    [Fact]
    public void EvaluateSwitch_WhenNoAlternativesRespond_KeepsResponsiveCurrent()
    {
        var current = new WarpPathCandidate
        {
            IsMasque = true,
            MasqueUseHttp2 = false,
            Host = "162.159.198.2",
            Port = 443,
            LatencyMs = 120,
            DownloadMbps = 20.0
        };

        var decision = WarpFastestSelector.EvaluateSwitch(current, new List<WarpPathCandidate>());
        Assert.Equal(WarpSwitchAction.AlreadyFastest, decision.Action);
        Assert.True(decision.Target!.IsMasque);
    }

    [Fact]
    public void EvaluateSwitch_NeverAbandonsSpeedVerifiedCurrentForUnverifiedCandidate()
    {
        var current = new WarpPathCandidate
        {
            IsMasque = false,
            Host = "162.159.195.1",
            Port = 4500,
            LatencyMs = 130,
            DownloadMbps = 22.0
        };
        var unverifiedAlt = new WarpPathCandidate
        {
            IsMasque = false,
            Host = "188.114.97.1",
            Port = 4500,
            LatencyMs = 45,
            DownloadMbps = 0
        };

        var decision = WarpFastestSelector.EvaluateSwitch(current, new[] { unverifiedAlt });
        Assert.Equal(WarpSwitchAction.AlreadyFastest, decision.Action);
        Assert.Equal("162.159.195.1", decision.Target!.Host);
    }

    [Fact]
    public void EvaluateSwitchWithCooldown_SuppressesSwitchDuringCooldownWhenCurrentIsResponsive()
    {
        var current = new WarpPathCandidate
        {
            IsMasque = false,
            Host = "162.159.195.1",
            Port = 4500,
            LatencyMs = 300,
            DownloadMbps = 5.0
        };
        var faster = new WarpPathCandidate
        {
            IsMasque = false,
            Host = "188.114.97.1",
            Port = 1701,
            LatencyMs = 40,
            DownloadMbps = 40.0
        };

        var now = new System.DateTime(2026, 12, 16, 20, 0, 10, System.DateTimeKind.Utc);
        var lastSwitch = now.AddSeconds(-8);

        var suppressed = WarpFastestSelector.EvaluateSwitchWithCooldown(current, new[] { faster }, lastSwitch, System.TimeSpan.FromSeconds(20), now);
        Assert.Equal(WarpSwitchAction.AlreadyFastest, suppressed.Action);

        var allowed = WarpFastestSelector.EvaluateSwitchWithCooldown(current, new[] { faster }, now.AddSeconds(-25), System.TimeSpan.FromSeconds(20), now);
        Assert.Equal(WarpSwitchAction.SwitchToTarget, allowed.Action);

        var unresponsiveAllowed = WarpFastestSelector.EvaluateSwitchWithCooldown(null, new[] { faster }, lastSwitch, System.TimeSpan.FromSeconds(20), now);
        Assert.Equal(WarpSwitchAction.SwitchToTarget, unresponsiveAllowed.Action);
    }
}
