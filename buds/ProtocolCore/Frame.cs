namespace BudsTray.Core.Protocol;

/// <summary>One RCSP frame: FE DC BA &lt;flags&gt; &lt;opcode&gt; &lt;len16 BE&gt; &lt;payload&gt; EF.</summary>
public readonly record struct Frame(byte Flags, byte Opcode, byte[] Payload)
{
    public const byte RequestFlags = 0xC4;
    public const byte ReplyFlags = 0x04;

    /// <summary>Bit 7 set: the buds initiated this frame (a notice or a request).</summary>
    public bool FromBuds => (Flags & 0x80) != 0;

    public byte[] ToBytes() => Encode(Flags, Opcode, Payload);

    /// <summary>A request from us: flags C4, body = counter + payload.</summary>
    public static byte[] Command(byte opcode, byte counter, ReadOnlySpan<byte> payload)
    {
        var body = new byte[1 + payload.Length];
        body[0] = counter;
        payload.CopyTo(body.AsSpan(1));
        return Encode(RequestFlags, opcode, body);
    }

    public static byte[] Encode(byte flags, byte opcode, ReadOnlySpan<byte> body)
    {
        if (body.Length > 0xFFFF) throw new ArgumentException("Frame body too long", nameof(body));
        var frame = new byte[8 + body.Length];
        frame[0] = 0xFE; frame[1] = 0xDC; frame[2] = 0xBA;
        frame[3] = flags;
        frame[4] = opcode;
        frame[5] = (byte)(body.Length >> 8);
        frame[6] = (byte)body.Length;
        body.CopyTo(frame.AsSpan(7));
        frame[^1] = 0xEF;
        return frame;
    }

    public bool Equals(Frame other) =>
        Flags == other.Flags && Opcode == other.Opcode && Payload.AsSpan().SequenceEqual(other.Payload);

    public override int GetHashCode() => HashCode.Combine(Flags, Opcode, Payload.Length);
}
