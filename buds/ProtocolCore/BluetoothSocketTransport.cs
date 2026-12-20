using System.Net.Sockets;

namespace BudsTray.Core.Transport;

/// <summary>RFCOMM connection to the buds' fd2d control service through Winsock's AF_BTH.</summary>
public sealed class BluetoothSocketTransport(ulong address) : IBudsTransport
{
    private readonly Socket _socket = new(BluetoothEndPoint.Bluetooth, SocketType.Stream, BluetoothEndPoint.Rfcomm);

    public ulong Address { get; } = address;

    /// <summary>
    /// Blocking connect on a worker thread: .NET's async connect uses ConnectEx, which needs a bound
    /// socket and fails with WSAEINVAL on AF_BTH. Cancelling closes the socket to abort the connect.
    /// </summary>
    public async Task ConnectAsync(CancellationToken ct)
    {
        await using var abort = ct.Register(() => _socket.Dispose());
        try
        {
            await Task.Run(() => _socket.Connect(new BluetoothEndPoint(Address, BluetoothEndPoint.BudsService)), CancellationToken.None);
        }
        catch (Exception) when (ct.IsCancellationRequested)
        {
            throw new OperationCanceledException(ct);
        }
    }

    public async Task SendAsync(ReadOnlyMemory<byte> data, CancellationToken ct)
    {
        while (!data.IsEmpty)
        {
            var sent = await _socket.SendAsync(data, SocketFlags.None, ct);
            data = data[sent..];
        }
    }

    public ValueTask<int> ReceiveAsync(Memory<byte> buffer, CancellationToken ct) =>
        _socket.ReceiveAsync(buffer, SocketFlags.None, ct);

    public ValueTask DisposeAsync()
    {
        try { _socket.Shutdown(SocketShutdown.Both); } catch (SocketException) { } catch (ObjectDisposedException) { }
        _socket.Dispose();
        return ValueTask.CompletedTask;
    }
}
