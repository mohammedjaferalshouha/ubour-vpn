using System;
using System.Collections.Generic;
using System.Linq;

namespace Ubour.Services;

public sealed class WarpPathCandidate
{
    public bool IsMasque { get; init; }
    public bool MasqueUseHttp2 { get; init; }
    public string Host { get; init; } = "";
    public int Port { get; init; }
    public long LatencyMs { get; init; }
    public double DownloadMbps { get; init; }
    public WarpLocationInfo? Location { get; init; }

    public string ProtocolLabel => IsMasque
        ? (MasqueUseHttp2 ? "MASQUE HTTP/2" : "MASQUE HTTP/3")
        : "WireGuard";

    public string FormatEndpointLabel()
    {
        if (IsMasque)
        {
            return MasqueUseHttp2 ? "MASQUE HTTP/2 (443)" : "MASQUE HTTP/3 (443)";
        }

        return !string.IsNullOrWhiteSpace(Host) && Port > 0
            ? $"{Host}:{Port}"
            : ProtocolLabel;
    }

    public bool IsSameEndpointAs(WarpPathCandidate? other)
    {
        if (other == null) return false;
        if (IsMasque != other.IsMasque) return false;
        if (IsMasque) return MasqueUseHttp2 == other.MasqueUseHttp2;

        return Port == other.Port &&
               string.Equals(Host, other.Host, StringComparison.OrdinalIgnoreCase);
    }
}

public enum WarpSwitchAction
{
    NoneAvailable,
    AlreadyFastest,
    SwitchToTarget
}

public sealed class WarpSwitchDecision
{
    public WarpSwitchAction Action { get; init; }
    public WarpPathCandidate? Target { get; init; }
    public WarpPathCandidate? CurrentMeasured { get; init; }
}

public static class WarpFastestSelector
{
    /// <summary>
    /// Computes a composite quality score balancing warm tunnel latency and download speed.
    /// Higher score is better.
    /// </summary>
    public static double ComputeQualityScore(WarpPathCandidate? candidate)
    {
        if (candidate == null || candidate.LatencyMs <= 0) return 0;

        double latencyScore = 3000.0 / Math.Max(20L, candidate.LatencyMs);
        double speedScore = candidate.DownloadMbps > 0 ? Math.Min(candidate.DownloadMbps, 100.0) : 0.0;
        double verifiedBonus = candidate.DownloadMbps > 0 ? 10.0 : 0.0;
        return verifiedBonus + latencyScore + speedScore;
    }

    public static WarpPathCandidate? SelectBestCandidate(IEnumerable<WarpPathCandidate>? candidates)
    {
        if (candidates == null) return null;

        return candidates
            .Where(c => c != null && c.LatencyMs > 0)
            .OrderByDescending(c => c.DownloadMbps > 0 ? 1 : 0)
            .ThenByDescending(ComputeQualityScore)
            .ThenBy(c => c.LatencyMs)
            .ThenByDescending(c => c.DownloadMbps)
            .FirstOrDefault();
    }

    /// <summary>
    /// Compares the active WARP path against probed alternatives and switches only when
    /// a meaningfully faster path is found (or the active tunnel is unresponsive).
    /// </summary>
    public static WarpSwitchDecision EvaluateSwitch(
        WarpPathCandidate? currentMeasured,
        IEnumerable<WarpPathCandidate>? candidates)
    {
        var best = SelectBestCandidate(candidates);
        bool currentResponsive = currentMeasured != null && currentMeasured.LatencyMs > 0;

        if (best == null)
        {
            return currentResponsive
                ? new WarpSwitchDecision
                {
                    Action = WarpSwitchAction.AlreadyFastest,
                    Target = currentMeasured,
                    CurrentMeasured = currentMeasured
                }
                : new WarpSwitchDecision
                {
                    Action = WarpSwitchAction.NoneAvailable,
                    CurrentMeasured = currentMeasured
                };
        }

        if (!currentResponsive)
        {
            return new WarpSwitchDecision
            {
                Action = WarpSwitchAction.SwitchToTarget,
                Target = best,
                CurrentMeasured = currentMeasured
            };
        }

        if (best.IsSameEndpointAs(currentMeasured))
        {
            return new WarpSwitchDecision
            {
                Action = WarpSwitchAction.AlreadyFastest,
                Target = currentMeasured,
                CurrentMeasured = currentMeasured
            };
        }

        bool currentHasSpeed = currentMeasured!.DownloadMbps > 0;
        bool bestHasSpeed = best.DownloadMbps > 0;

        if (!currentHasSpeed && bestHasSpeed)
        {
            return new WarpSwitchDecision
            {
                Action = WarpSwitchAction.SwitchToTarget,
                Target = best,
                CurrentMeasured = currentMeasured
            };
        }

        if (currentHasSpeed && !bestHasSpeed)
        {
            return new WarpSwitchDecision
            {
                Action = WarpSwitchAction.AlreadyFastest,
                Target = currentMeasured,
                CurrentMeasured = currentMeasured
            };
        }

        double currentScore = ComputeQualityScore(currentMeasured);
        double bestScore = ComputeQualityScore(best);

        bool muchLowerLatency =
            best.LatencyMs <= currentMeasured.LatencyMs - 25 &&
            best.LatencyMs <= (long)(currentMeasured.LatencyMs * 0.85) &&
            (!currentHasSpeed || best.DownloadMbps >= currentMeasured.DownloadMbps * 0.80);

        bool muchHigherSpeed =
            currentHasSpeed && bestHasSpeed &&
            best.DownloadMbps >= currentMeasured.DownloadMbps * 1.25 &&
            best.DownloadMbps >= currentMeasured.DownloadMbps + 3.0 &&
            best.LatencyMs <= currentMeasured.LatencyMs + 50;

        bool muchBetterOverall = bestScore >= currentScore * 1.15;

        if (muchLowerLatency || muchHigherSpeed || muchBetterOverall)
        {
            return new WarpSwitchDecision
            {
                Action = WarpSwitchAction.SwitchToTarget,
                Target = best,
                CurrentMeasured = currentMeasured
            };
        }

        return new WarpSwitchDecision
        {
            Action = WarpSwitchAction.AlreadyFastest,
            Target = currentMeasured,
            CurrentMeasured = currentMeasured
        };
    }

    /// <summary>
    /// Applies a cooldown guard before switching live responsive sessions to prevent path flapping.
    /// When the current tunnel is unresponsive, switches immediately without waiting for cooldown.
    /// </summary>
    public static WarpSwitchDecision EvaluateSwitchWithCooldown(
        WarpPathCandidate? currentMeasured,
        IEnumerable<WarpPathCandidate>? candidates,
        DateTime lastSwitchUtc,
        TimeSpan cooldown,
        DateTime? nowUtc = null)
    {
        var decision = EvaluateSwitch(currentMeasured, candidates);
        if (decision.Action != WarpSwitchAction.SwitchToTarget)
        {
            return decision;
        }

        bool currentResponsive = currentMeasured != null && currentMeasured.LatencyMs > 0;
        if (!currentResponsive || lastSwitchUtc == DateTime.MinValue)
        {
            return decision;
        }

        DateTime now = nowUtc ?? DateTime.UtcNow;
        if (now - lastSwitchUtc < cooldown)
        {
            return new WarpSwitchDecision
            {
                Action = WarpSwitchAction.AlreadyFastest,
                Target = currentMeasured,
                CurrentMeasured = currentMeasured
            };
        }

        return decision;
    }
}
