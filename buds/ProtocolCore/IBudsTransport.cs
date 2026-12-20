namespace BudsTray.Core.Transport;

/// <summary>A byte stream to the buds' control channel.</summary>
public interface IBudsTransport : IAsyncDisposable
{
    Task ConnectAsync(CancellationToken ct);

    Task SendAsync(ReadOnlyMemory<byte> data, CancellationToken ct);

    /// <summary>Returns the number of bytes read; 0 means the channel closed.</summary>
    ValueTask<int> ReceiveAsync(Memory<byte> buffer, CancellationToken ct);
}
