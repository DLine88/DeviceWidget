namespace BudsTray.Core.Protocol;

/// <summary>Setting records: &lt;len&gt; &lt;id16 BE&gt; &lt;value&gt;, where len covers id + value.</summary>
public static class ConfigRecords
{
    private const ushort ExtendedId = 0x0034;

    public static IReadOnlyDictionary<ushort, byte[]> Parse(ReadOnlySpan<byte> data)
    {
        var records = new Dictionary<ushort, byte[]>();
        var pos = 0;
        while (pos < data.Length)
        {
            if (pos + 3 > data.Length) throw new FormatException("Truncated setting record");
            int length = data[pos];
            var id = (ushort)((data[pos + 1] << 8) | data[pos + 2]);
            int valueStart, end;
            if (length == 0xFF)
            {
                // Extended form: FF <id 0034> <len16 BE> <value>. Unknown extended IDs have no safe boundary.
                if (id != ExtendedId || pos + 5 > data.Length) throw new FormatException("Unsupported extended record");
                valueStart = pos + 5;
                end = valueStart + ((data[pos + 3] << 8) | data[pos + 4]);
            }
            else
            {
                if (length < 2) throw new FormatException("Setting record too short");
                valueStart = pos + 3;
                end = pos + 1 + length;
            }
            if (end > data.Length) throw new FormatException("Setting record overruns data");
            if (!records.TryAdd(id, data[valueStart..end].ToArray())) throw new FormatException("Duplicate setting record");
            pos = end;
        }
        return records;
    }

    public static byte[] Write(ushort id, ReadOnlySpan<byte> value)
    {
        if (value.Length > 0xFD) throw new ArgumentException("Setting value too long", nameof(value));
        var record = new byte[3 + value.Length];
        record[0] = (byte)(2 + value.Length);
        record[1] = (byte)(id >> 8);
        record[2] = (byte)id;
        value.CopyTo(record.AsSpan(3));
        return record;
    }
}
