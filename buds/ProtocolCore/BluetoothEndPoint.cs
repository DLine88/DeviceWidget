using System.Buffers.Binary;
using System.Globalization;
using System.Net;
using System.Net.Sockets;

namespace BudsTray.Core.Transport;

/// <summary>
/// A Winsock SOCKADDR_BTH (packed, 30 bytes): family, address, service class GUID, port.
/// With port 0, Windows looks up the RFCOMM channel for the service by SDP itself.
/// </summary>
public sealed class BluetoothEndPoint(ulong address, Guid service, uint port = 0) : EndPoint
{
    public const AddressFamily Bluetooth = (AddressFamily)32;
    public const ProtocolType Rfcomm = (ProtocolType)3;
    private const int Size = 30;

    public static readonly Guid BudsService = Guid.Parse("0000fd2d-0000-1000-8000-00805f9b34fb");

    public ulong Address { get; } = address;
    public Guid Service { get; } = service;
    public uint Port { get; } = port;

    public override AddressFamily AddressFamily => Bluetooth;

    public override SocketAddress Serialize()
    {
        var socketAddress = new SocketAddress(Bluetooth, Size);
        Span<byte> span = stackalloc byte[Size];
        BinaryPrimitives.WriteUInt16LittleEndian(span, 32);
        BinaryPrimitives.WriteUInt64LittleEndian(span[2..], Address);
        Service.TryWriteBytes(span[10..26]);
        BinaryPrimitives.WriteUInt32LittleEndian(span[26..], Port);
        for (int i = 0; i < Size; i++) socketAddress[i] = span[i];
        return socketAddress;
    }

    public override EndPoint Create(SocketAddress socketAddress)
    {
        Span<byte> span = stackalloc byte[Size];
        for (int i = 0; i < Size; i++) span[i] = socketAddress[i];
        return new BluetoothEndPoint(
            BinaryPrimitives.ReadUInt64LittleEndian(span[2..]),
            new Guid(span[10..26]),
            BinaryPrimitives.ReadUInt32LittleEndian(span[26..]));
    }

    public override string ToString() => $"{FormatAddress(Address)} {Service} port {Port}";

    public static ulong ParseAddress(string text)
    {
        var parts = text.Trim().Split(':', '-');
        if (parts.Length != 6) throw new FormatException("A Bluetooth address has 6 parts, like 54:84:50:08:C9:F7");
        ulong value = 0;
        foreach (var part in parts)
        {
            if (part.Length != 2 || !byte.TryParse(part, NumberStyles.HexNumber, CultureInfo.InvariantCulture, out var b))
                throw new FormatException($"'{part}' is not a hex byte");
            value = (value << 8) | b;
        }
        return value;
    }

    public static string FormatAddress(ulong address) =>
        string.Join(':', Enumerable.Range(0, 6).Select(i => ((address >> (8 * (5 - i))) & 0xFF).ToString("X2")));
}
