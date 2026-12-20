using System.Text;

namespace BudsTray.Core.Protocol;

public readonly record struct BatteryLevel(int Percent, bool Charging)
{
    /// <summary>Byte ≥ 128 means charging (value − 128); 0xFF or above 100 means unknown.</summary>
    public static BatteryLevel? Decode(byte raw)
    {
        if (raw == 0xFF) return null;
        var charging = raw >= 128;
        var percent = charging ? raw - 128 : raw;
        return percent <= 100 ? new BatteryLevel(percent, charging) : null;
    }
}

public sealed record BatteryLevels(BatteryLevel? Left, BatteryLevel? Right, BatteryLevel? Case);

/// <summary>Device info from the opcode 02 reply: name, VID/PID, firmware and battery.</summary>
public sealed record TargetInfo(string? Name, ushort? Vid, ushort? Pid, string? Firmware, BatteryLevels? Battery)
{
    public const byte Opcode = 0x02;
    public const byte BatteryNoticeOpcode = 0x0E;
    public static readonly byte[] RequestAll = [0xFF, 0xFF, 0xFF, 0xFF];

    public static TargetInfo ParseReply(Frame reply)
    {
        if (reply.Opcode != Opcode || reply.FromBuds || reply.Payload.Length < 2)
            throw new FormatException("Not a target-info reply");
        if (reply.Payload[0] != 0) throw new FormatException($"Target-info request rejected (status 0x{reply.Payload[0]:X2})");
        return ParseFields(reply.Payload.AsSpan(2));
    }

    /// <summary>Fields after status and counter: &lt;len&gt; &lt;type&gt; &lt;value(len−1)&gt;.</summary>
    public static TargetInfo ParseFields(ReadOnlySpan<byte> fields)
    {
        var parsed = SplitFields(fields);
        string? name = parsed.TryGetValue(0x00, out var n) ? Encoding.ASCII.GetString(n).TrimEnd('\0') : null;
        string? firmware = parsed.TryGetValue(0x01, out var f) && f.Length >= 2 ? DecodeVersion(f) : null;
        ushort? vid = null, pid = null;
        if (parsed.TryGetValue(0x03, out var id) && id.Length == 4)
        {
            vid = (ushort)((id[0] << 8) | id[1]);
            pid = (ushort)((id[2] << 8) | id[3]);
        }
        var battery = parsed.TryGetValue(0x07, out var b) ? DecodeBattery(b) : null;
        return new TargetInfo(name, vid, pid, firmware, battery);
    }

    /// <summary>Battery notice pushed by the buds: opcode 0x0E, payload = seq + fields, battery in field type 0.</summary>
    public static BatteryLevels? ParseBatteryNotice(Frame notice)
    {
        if (notice.Opcode != BatteryNoticeOpcode || !notice.FromBuds || notice.Payload.Length < 1) return null;
        try
        {
            return SplitFields(notice.Payload.AsSpan(1)).TryGetValue(0x00, out var b) ? DecodeBattery(b) : null;
        }
        catch (FormatException)
        {
            return null;
        }
    }

    private static Dictionary<byte, byte[]> SplitFields(ReadOnlySpan<byte> data)
    {
        var fields = new Dictionary<byte, byte[]>();
        var pos = 0;
        while (pos < data.Length)
        {
            int length = data[pos];
            var end = pos + 1 + length;
            if (length < 1 || end > data.Length) throw new FormatException("Invalid device field length");
            fields.TryAdd(data[pos + 1], data[(pos + 2)..end].ToArray());
            pos = end;
        }
        return fields;
    }

    private static string DecodeVersion(byte[] value) =>
        string.Join('.', value[0] >> 4, value[0] & 0xF, value[1] >> 4, value[1] & 0xF);

    private static BatteryLevels? DecodeBattery(byte[] values)
    {
        if (values.Length is < 1 or > 3) return null;
        BatteryLevel? At(int i) => i < values.Length ? BatteryLevel.Decode(values[i]) : null;
        return new BatteryLevels(At(0), At(1), At(2));
    }
}
