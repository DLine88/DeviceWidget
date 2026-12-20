namespace BudsTray.Core.Auth;

/// <summary>
/// The SAFER+ variant Xiaomi/Redmi buds use for the pairing handshake (128-bit key, 8 rounds).
/// Ported from MiBudsClient's infrastructure/bluetooth/auth/safer_plus.py (GPL-3.0).
/// </summary>
public static class SaferPlus
{
    private const int BlockSize = 16;
    private const int Pattern = 0x9999;

    private static readonly byte[] Seq =
        [0x11, 0x22, 0x33, 0x33, 0x22, 0x11, 0x11, 0x22, 0x33, 0x33, 0x22, 0x11, 0x11, 0x22, 0x33, 0x33];

    private static readonly byte[,] Coefficients =
    {
        { 2, 1, 1, 1, 4, 2, 1, 1, 2, 2, 4, 2, 4, 4, 16, 8 },
        { 2, 1, 1, 1, 4, 2, 1, 1, 1, 1, 2, 1, 2, 2, 8, 4 },
        { 1, 1, 4, 2, 2, 2, 4, 2, 16, 8, 4, 4, 2, 1, 1, 1 },
        { 1, 1, 4, 2, 1, 1, 2, 1, 8, 4, 2, 2, 2, 1, 1, 1 },
        { 16, 8, 2, 2, 4, 2, 4, 4, 1, 1, 4, 2, 1, 1, 2, 1 },
        { 8, 4, 1, 1, 2, 1, 2, 2, 1, 1, 4, 2, 1, 1, 2, 1 },
        { 2, 2, 4, 2, 4, 4, 16, 8, 2, 1, 1, 1, 4, 2, 1, 1 },
        { 1, 1, 2, 1, 2, 2, 8, 4, 2, 1, 1, 1, 4, 2, 1, 1 },
        { 4, 2, 4, 4, 16, 8, 2, 2, 1, 1, 2, 1, 1, 1, 4, 2 },
        { 2, 1, 2, 2, 8, 4, 1, 1, 1, 1, 2, 1, 1, 1, 4, 2 },
        { 4, 4, 16, 8, 1, 1, 2, 1, 4, 2, 1, 1, 4, 2, 2, 2 },
        { 2, 2, 8, 4, 1, 1, 2, 1, 4, 2, 1, 1, 2, 1, 1, 1 },
        { 1, 1, 2, 1, 1, 1, 4, 2, 4, 4, 16, 8, 2, 2, 4, 2 },
        { 1, 1, 2, 1, 1, 1, 4, 2, 2, 2, 8, 4, 1, 1, 2, 1 },
        { 4, 2, 1, 1, 2, 1, 1, 1, 4, 2, 2, 2, 16, 8, 4, 4 },
        { 4, 2, 1, 1, 2, 1, 1, 1, 2, 1, 1, 1, 8, 4, 2, 2 },
    };

    private static readonly byte[] Exp = new byte[256];
    private static readonly byte[] Log = new byte[256];
    private static readonly byte[,] Bias = new byte[BlockSize, BlockSize];

    static SaferPlus()
    {
        for (var i = 0; i < 256; i++)
            Exp[i] = i == 128 ? (byte)0 : (byte)(ModPow45(i) % 256);
        Log[0] = 128;
        for (var i = 1; i < 256; i++)
        {
            var value = ModPow45(i);
            if (value != 256) Log[value] = (byte)i;
        }
        for (var i = 0; i < BlockSize; i++)
            for (var j = 0; j < BlockSize; j++)
                Bias[i, j] = (byte)(ModPow45(ModPow45(17 * (i + 2) + (j + 1))) % 256);
    }

    /// <summary>The answer to a 16-byte challenge: the fixed block encrypted with the challenge as key.</summary>
    public static byte[] ChallengeResponse(ReadOnlySpan<byte> challenge)
    {
        if (challenge.Length != BlockSize) throw new ArgumentException("SAFER+ challenge must be 16 bytes", nameof(challenge));
        return Encrypt(Seq, challenge);
    }

    private static byte[] Encrypt(ReadOnlySpan<byte> plaintext, ReadOnlySpan<byte> key)
    {
        var keys = KeySchedule(key);
        var block = plaintext.ToArray();
        var mixed = new byte[BlockSize];
        for (var round = 0; round < 8; round++)
        {
            if (round == 2)
                for (var i = 0; i < BlockSize; i++) block[i] = Combine(block[i], plaintext[i], i);
            for (var i = 0; i < BlockSize; i++)
            {
                var b = Combine(block[i], keys[2 * round][i], i);
                b = XorBit(i) ? Exp[b] : Log[b];
                var k = keys[2 * round + 1][i];
                block[i] = XorBit(i) ? (byte)(k + b) : (byte)(k ^ b);
            }
            for (var i = 0; i < BlockSize; i++)
            {
                var sum = 0;
                for (var j = 0; j < BlockSize; j++) sum += Coefficients[i, j] * block[j];
                mixed[i] = (byte)sum;
            }
            Array.Copy(mixed, block, BlockSize);
        }
        for (var i = 0; i < BlockSize; i++)
            block[i] = XorBit(i) ? (byte)(keys[16][i] ^ block[i]) : (byte)(keys[16][i] + block[i]);
        return block;
    }

    private static byte[][] KeySchedule(ReadOnlySpan<byte> key)
    {
        var first = key.ToArray();
        first[15] ^= 6;
        var register = new byte[17];
        first.CopyTo(register, 0);
        foreach (var b in first) register[16] ^= b;
        var keys = new byte[17][];
        keys[0] = first;
        for (var k = 1; k <= 16; k++)
        {
            for (var i = 0; i < 17; i++) register[i] = (byte)((register[i] << 3) | (register[i] >> 5));
            keys[k] = new byte[BlockSize];
            for (var i = 0; i < BlockSize; i++) keys[k][i] = (byte)(register[(k + i) % 17] + Bias[k - 1, i]);
        }
        return keys;
    }

    private static bool XorBit(int i) => (Pattern & (1 << i)) != 0;

    private static byte Combine(byte value, byte other, int i) => XorBit(i) ? (byte)(value ^ other) : (byte)(value + other);

    private static int ModPow45(int exponent)
    {
        long result = 1, b = 45;
        for (var e = exponent; e > 0; e >>= 1)
        {
            if ((e & 1) != 0) result = result * b % 257;
            b = b * b % 257;
        }
        return (int)result;
    }
}
