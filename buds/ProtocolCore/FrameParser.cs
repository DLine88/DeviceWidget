namespace BudsTray.Core.Protocol;

/// <summary>Reassembles RCSP frames from a byte stream that may split or coalesce them.</summary>
public sealed class FrameParser
{
    /// <summary>Real frames are small; a larger declared length means we locked onto garbage.</summary>
    public const int MaxPayload = 4096;

    private readonly List<byte> _buffer = new();

    public int BufferedBytes => _buffer.Count;

    public IReadOnlyList<Frame> Feed(ReadOnlySpan<byte> data)
    {
        foreach (var b in data) _buffer.Add(b);
        var frames = new List<Frame>();
        while (_buffer.Count > 0)
        {
            var start = FindHeader(0);
            if (start < 0)
            {
                // Keep a possible partial header (FE or FE DC) at the end.
                var keep = Math.Min(2, _buffer.Count);
                _buffer.RemoveRange(0, _buffer.Count - keep);
                break;
            }
            if (start > 0) _buffer.RemoveRange(0, start);
            if (_buffer.Count < 7) break;

            var payloadLength = (_buffer[5] << 8) | _buffer[6];
            if (payloadLength > MaxPayload)
            {
                _buffer.RemoveAt(0);
                continue;
            }
            var frameLength = 8 + payloadLength;
            if (_buffer.Count < frameLength) break;
            if (_buffer[frameLength - 1] != 0xEF)
            {
                _buffer.RemoveAt(0);
                continue;
            }
            var payload = _buffer.GetRange(7, payloadLength).ToArray();
            frames.Add(new Frame(_buffer[3], _buffer[4], payload));
            _buffer.RemoveRange(0, frameLength);
        }
        return frames;
    }

    /// <summary>Hands off unparsed bytes (used when switching from the handshake to normal traffic).</summary>
    public byte[] TakeBuffer()
    {
        var data = _buffer.ToArray();
        _buffer.Clear();
        return data;
    }

    public void Reset() => _buffer.Clear();

    private int FindHeader(int from)
    {
        for (var i = from; i + 2 < _buffer.Count; i++)
            if (_buffer[i] == 0xFE && _buffer[i + 1] == 0xDC && _buffer[i + 2] == 0xBA)
                return i;
        return -1;
    }
}
