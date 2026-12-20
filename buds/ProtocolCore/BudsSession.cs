using BudsTray.Core.Auth;
using BudsTray.Core.Protocol;
using BudsTray.Core.Transport;

namespace BudsTray.Core.Session;

/// <summary>Status byte and the payload after status + counter.</summary>
public readonly record struct Reply(byte Status, byte[] Data);

public enum ReadOutcome { Ok, Rejected, Missing, Timeout }

public readonly record struct ReadResult(ReadOutcome Outcome, byte[]? Value, byte Status)
{
    public bool Equals(ReadResult other) =>
        Outcome == other.Outcome && Status == other.Status &&
        (Value is null ? other.Value is null : other.Value is not null && Value.AsSpan().SequenceEqual(other.Value));

    public override int GetHashCode() => HashCode.Combine(Outcome, Status);
}

public enum WriteOutcome { Ok, Rejected, Timeout }

/// <summary>
/// An authenticated control channel: one background reader, one request in flight at a time,
/// replies matched by opcode + counter, and buds-initiated frames raised as notices.
/// </summary>
public sealed class BudsSession : IAsyncDisposable
{
    public const byte ReadOpcode = 0xF3;
    public const byte WriteOpcode = 0xF2;

    private readonly IBudsTransport _transport;
    private readonly FrameParser _parser;
    private readonly SemaphoreSlim _gate = new(1, 1);
    private readonly SemaphoreSlim _sendLock = new(1, 1);
    private Task? _disposed;
    private readonly CancellationTokenSource _stop = new();
    private readonly object _lock = new();
    private Pending? _pending;
    private byte _counter = 0x30;
    private Exception? _closedBy;
    private bool _closed;
    private Task _readLoop = Task.CompletedTask;

    private sealed record Pending(byte Opcode, byte Counter, TaskCompletionSource<Reply> Completion);

    private BudsSession(IBudsTransport transport, FrameParser parser)
    {
        _transport = transport;
        _parser = parser;
    }

    /// <summary>Raised on the reader thread for every frame the buds initiate.</summary>
    public event Action<Frame>? Notice;

    /// <summary>Raised once when the channel closes; the argument is the cause, if any.</summary>
    public event Action<Exception?>? Closed;

    public bool IsClosed { get { lock (_lock) return _closed; } }

    public static async Task<BudsSession> OpenAsync(IBudsTransport transport, Func<int, byte[]> random,
        TimeSpan authTimeout, CancellationToken ct)
    {
        try
        {
            return await OpenCoreAsync(transport, random, authTimeout, ct);
        }
        catch
        {
            await transport.DisposeAsync();
            throw;
        }
    }

    private static async Task<BudsSession> OpenCoreAsync(IBudsTransport transport, Func<int, byte[]> random,
        TimeSpan authTimeout, CancellationToken ct)
    {
        await transport.ConnectAsync(ct);
        using var deadline = CancellationTokenSource.CreateLinkedTokenSource(ct);
        deadline.CancelAfter(authTimeout);

        var auth = new AuthHandshake(random);
        var parser = new FrameParser();
        var leftover = new List<Frame>();
        var buffer = new byte[1024];
        try
        {
            await transport.SendAsync(auth.Start(), deadline.Token);
            while (!auth.Done)
            {
                var read = await transport.ReceiveAsync(buffer, deadline.Token);
                if (read == 0) throw new AuthException("Buds closed the channel during the handshake");
                foreach (var frame in parser.Feed(buffer.AsSpan(0, read)))
                {
                    if (auth.Done) { leftover.Add(frame); continue; }
                    IReadOnlyList<byte[]> replies;
                    try
                    {
                        replies = auth.Feed(frame);
                    }
                    catch (AuthException e) when (e.FinalReply is not null)
                    {
                        await transport.SendAsync(e.FinalReply, CancellationToken.None);
                        throw;
                    }
                    foreach (var reply in replies) await transport.SendAsync(reply, deadline.Token);
                }
            }
        }
        catch (OperationCanceledException) when (!ct.IsCancellationRequested)
        {
            throw new AuthException("Handshake timed out");
        }

        var session = new BudsSession(transport, parser);
        session._readLoop = Task.Run(() => session.ReadLoopAsync(leftover));
        return session;
    }

    public async Task<Reply> RequestAsync(byte opcode, ReadOnlyMemory<byte> payload, TimeSpan timeout, CancellationToken ct)
    {
        await _gate.WaitAsync(ct);
        Pending pending;
        try
        {
            lock (_lock)
            {
                if (_closed) throw new IOException("The buds' channel is closed", _closedBy);
                _counter = unchecked((byte)(_counter + 1));
                pending = new Pending(opcode, _counter, new TaskCompletionSource<Reply>(TaskCreationOptions.RunContinuationsAsynchronously));
                _pending = pending;
            }
            try
            {
                await SendAsync(Frame.Command(opcode, pending.Counter, payload.Span), ct);
            }
            catch (Exception e) when (e is not OperationCanceledException)
            {
                Close(e);
                throw new IOException("Sending to the buds failed", e);
            }
            return await pending.Completion.Task.WaitAsync(timeout, ct);
        }
        finally
        {
            lock (_lock) _pending = null;
            _gate.Release();
        }
    }

    public async Task<ReadResult> ReadConfigAsync(ushort id, TimeSpan timeout, CancellationToken ct)
    {
        Reply reply;
        try
        {
            reply = await RequestAsync(ReadOpcode, new[] { (byte)(id >> 8), (byte)id }, timeout, ct);
        }
        catch (TimeoutException)
        {
            return new ReadResult(ReadOutcome.Timeout, null, 0);
        }
        if (reply.Status != 0) return new ReadResult(ReadOutcome.Rejected, null, reply.Status);
        try
        {
            return ConfigRecords.Parse(reply.Data).TryGetValue(id, out var value)
                ? new ReadResult(ReadOutcome.Ok, value, 0)
                : new ReadResult(ReadOutcome.Missing, null, 0);
        }
        catch (FormatException)
        {
            return new ReadResult(ReadOutcome.Missing, null, 0);
        }
    }

    public async Task<WriteOutcome> WriteConfigAsync(ushort id, ReadOnlyMemory<byte> value, TimeSpan timeout, CancellationToken ct)
    {
        try
        {
            var reply = await RequestAsync(WriteOpcode, ConfigRecords.Write(id, value.Span), timeout, ct);
            return reply.Status == 0 ? WriteOutcome.Ok : WriteOutcome.Rejected;
        }
        catch (TimeoutException)
        {
            return WriteOutcome.Timeout;
        }
    }

    /// <summary>Safe to call more than once and from several threads; later calls wait for the first.</summary>
    public ValueTask DisposeAsync()
    {
        var first = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var running = Interlocked.CompareExchange(ref _disposed, first.Task, null);
        if (running is not null) return new ValueTask(running);
        _ = DisposeCoreAsync(first);
        return new ValueTask(first.Task);
    }

    private async Task DisposeCoreAsync(TaskCompletionSource done)
    {
        try
        {
            _stop.Cancel();
            Close(null);
            await _transport.DisposeAsync().ConfigureAwait(false);
            try { await _readLoop.ConfigureAwait(false); } catch { /* already reported through Closed */ }
        }
        finally
        {
            done.TrySetResult();
        }
    }

    private async Task SendAsync(byte[] frame, CancellationToken ct)
    {
        await _sendLock.WaitAsync(ct).ConfigureAwait(false);
        try
        {
            await _transport.SendAsync(frame, ct).ConfigureAwait(false);
        }
        finally
        {
            _sendLock.Release();
        }
    }

    /// <summary>
    /// The buds set flag bits 7 and 6 on a frame that wants an acknowledgement (MiBudsClient dispatch.py);
    /// the ACK is <c>04 &lt;op&gt; [00, seq]</c>. This is a protocol reply, never a settings write.
    /// </summary>
    private void Acknowledge(Frame frame)
    {
        if ((frame.Flags & 0xC0) != 0xC0 || frame.Payload.Length == 0) return;
        var ack = Frame.Encode(Frame.ReplyFlags, frame.Opcode, [0x00, frame.Payload[0]]);
        _ = Task.Run(async () =>
        {
            try { await SendAsync(ack, _stop.Token).ConfigureAwait(false); }
            catch { /* the read loop reports a dead channel */ }
        });
    }

    private async Task ReadLoopAsync(List<Frame> leftover)
    {
        Dispatch(leftover);
        var buffer = new byte[1024];
        try
        {
            while (!_stop.IsCancellationRequested)
            {
                var read = await _transport.ReceiveAsync(buffer, _stop.Token);
                if (read == 0) { Close(new IOException("The buds closed the channel")); return; }
                Dispatch(_parser.Feed(buffer.AsSpan(0, read)));
            }
        }
        catch (OperationCanceledException) when (_stop.IsCancellationRequested)
        {
            Close(null);
        }
        catch (Exception e)
        {
            Close(e);
        }
    }

    private void Dispatch(IEnumerable<Frame> frames)
    {
        foreach (var frame in frames)
        {
            if (frame.FromBuds)
            {
                Acknowledge(frame);
                RaiseNotice(frame);
                continue;
            }
            TaskCompletionSource<Reply>? match = null;
            lock (_lock)
            {
                if (_pending is { } p && p.Opcode == frame.Opcode && frame.Payload.Length >= 2 && frame.Payload[1] == p.Counter)
                    match = p.Completion;
            }
            if (match is not null) match.TrySetResult(new Reply(frame.Payload[0], frame.Payload[2..]));
            else if (frame.Opcode == 0xF4) RaiseNotice(frame); // state change sent with reply flags
        }
    }

    private void RaiseNotice(Frame frame)
    {
        try { Notice?.Invoke(frame); } catch { /* a faulty subscriber must not kill the reader */ }
    }

    private void Close(Exception? cause)
    {
        Pending? pending;
        lock (_lock)
        {
            if (_closed) return;
            _closed = true;
            _closedBy = cause;
            pending = _pending;
        }
        pending?.Completion.TrySetException(new IOException("The buds' channel closed", cause));
        try { Closed?.Invoke(cause); } catch { /* ignore subscriber faults */ }
    }
}
