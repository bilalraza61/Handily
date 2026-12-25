package com.bilaldev61.handily.transfer

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.interfaces.ECPrivateKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec

class HandshakeTest {
  private val certificate = "the sender's certificate".toByteArray()

  private class Example(
    val names: Pair<String, String>,
    val w: String,
    val x: String,
    val pA: String,
    val y: String,
    val pB: String,
    val confirmationA: String,
    val confirmationB: String,
  )

  @Test
  fun `gives the results that RFC 9382 lists in appendix B`() {
    for (example in EXAMPLES) {
      val code = CodeKey { BigInteger(example.w, 16) }
      val a = Handshake(Handshake.Role.RECEIVER, code, ByteArray(0), example.names, BigInteger(example.x, 16))
      val b = Handshake(Handshake.Role.SENDER, code, ByteArray(0), example.names, BigInteger(example.y, 16))

      assertEquals(example.pA, Wire.toHex(a.share))
      assertEquals(example.pB, Wire.toHex(b.share))
      for (proofs in listOf(a.proofs(b.share), b.proofs(a.share))) {
        assertEquals(example.confirmationA, Wire.toHex(proofs.receiver))
        assertEquals(example.confirmationB, Wire.toHex(proofs.sender))
      }
    }
  }

  @Test
  fun `multiplies points like Java does`() {
    val generator = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }
    repeat(20) {
      val pair = generator.generateKeyPair()
      val expected = (pair.public as ECPublicKey).w
      val point = P256.GENERATOR * (pair.private as ECPrivateKey).s
      assertEquals(expected.affineX, point.x)
      assertEquals(expected.affineY, point.y)
    }
  }

  @Test
  fun `calculates correctly at the edges of the curve`() {
    val g = P256.GENERATOR
    val minusOne = P256.ORDER - BigInteger.ONE
    assertEquals(g, g * BigInteger.ONE)
    assertEquals(g + g, g * BigInteger.valueOf(2))
    assertEquals(g + g + g, g * BigInteger.valueOf(3))
    assertEquals(g.x, (g * minusOne).x)
    assertEquals(g, g * minusOne * minusOne)
    assertThrows(IOException::class.java) { g - g }
  }

  @Test
  fun `proofs match only for the same code and the same certificate`() {
    val code = CodeKey(1)
    assertTrue(agree(code, certificate, CodeKey(1), certificate))
    assertFalse(agree(code, certificate, CodeKey(2), certificate))
    assertFalse(agree(code, certificate, code, "someone else's certificate".toByteArray()))
  }

  @Test
  fun `every connection has a share of its own`() {
    val code = CodeKey(1)
    val shares = List(5) { Wire.toHex(Handshake(Handshake.Role.SENDER, code, certificate).share) }
    assertEquals(5, shares.toSet().size)
  }

  @Test
  fun `refuses shares that are not points on the curve`() {
    val share = P256.GENERATOR.encode()
    val changed = share.copyOf().also { it[64] = (it[64] + 1).toByte() }
    val handshake = Handshake(Handshake.Role.SENDER, CodeKey(1), certificate)
    for (bad in listOf(ByteArray(0), ByteArray(65), share.copyOf(64), changed, byteArrayOf(4) + ByteArray(64) { -1 })) {
      assertThrows(IOException::class.java) { handshake.proofs(bad) }
    }
    assertArrayEquals(share, P256.decode(share).encode())
  }

  private fun agree(code: CodeKey, seen: ByteArray, otherCode: CodeKey, otherSeen: ByteArray): Boolean {
    val receiver = Handshake(Handshake.Role.RECEIVER, code, seen)
    val sender = Handshake(Handshake.Role.SENDER, otherCode, otherSeen)
    val mine = receiver.proofs(sender.share)
    val theirs = sender.proofs(receiver.share)
    val matches = listOf(mine.receiver to theirs.receiver, mine.sender to theirs.sender)
      .map { (a, b) -> a.contentEquals(b) }
    assertEquals("Either both proofs match or none", 1, matches.toSet().size)
    return matches.first()
  }

  private companion object {
    val EXAMPLES = listOf(
      Example(
        "server" to "client",
        "2ee57912099d31560b3a44b1184b9b4866e904c49d12ac5042c97dca461b1a5f",
        "43dd0fd7215bdcb482879fca3220c6a968e66d70b1356cac18bb26c84a78d729",
        "04a56fa807caaa53a4d28dbb9853b9815c61a411118a6fe516a8798434751470f9" +
          "010153ac33d0d5f2047ffdb1a3e42c9b4e6be662766e1eeb4116988ede5f912c",
        "dcb60106f276b02606d8ef0a328c02e4b629f84f89786af5befb0bc75b6e66be",
        "0406557e482bd03097ad0cbaa5df82115460d951e3451962f1eaf4367a420676d0" +
          "9857ccbc522686c83d1852abfa8ed6e4a1155cf8f1543ceca528afb591a1e0b7",
        "58ad4aa88e0b60d5061eb6b5dd93e80d9c4f00d127c65b3b35b1b5281fee38f0",
        "d3e2e547f1ae04f2dbdbf0fc4b79f8ecff2dff314b5d32fe9fcef2fb26dc459b",
      ),
      Example(
        "" to "client",
        "0548d8729f730589e579b0475a582c1608138ddf7054b73b5381c7e883e2efae",
        "403abbe3b1b4b9ba17e3032849759d723939a27a27b9d921c500edde18ed654b",
        "04a897b769e681c62ac1c2357319a3d363f610839c4477720d24cbe32f5fd85f44" +
          "fb92ba966578c1b712be6962498834078262caa5b441ecfa9d4a9485720e918a",
        "903023b6598908936ea7c929bd761af6039577a9c3f9581064187c3049d87065",
        "04e0f816fd1c35e22065d5556215c097e799390d16661c386e0ecc84593974a61b" +
          "881a8c82327687d0501862970c64565560cb5671f696048050ca66ca5f8cc7fc",
        "47d29e6666af1b7dd450d571233085d7a9866e4d49d2645e2df975489521232b",
        "3313c5cefc361d27fb16847a91c2a73b766ffa90a4839122a9b70a2f6bd1d6df",
      ),
      Example(
        "server" to "",
        "626e0cdc7b14c9db3e52a0b1b3a768c98e37852d5db30febe0497b14eae8c254",
        "07adb3db6bc623d3399726bfdbfd3d15a58ea776ab8a308b00392621291f9633",
        "04f88fb71c99bfffaea370966b7eb99cd4be0ff1a7d335caac4211c4afd855e2e1" +
          "5a873b298503ad8ba1d9cbb9a392d2ba309b48bfd7879aefd0f2cea6009763b0",
        "b6a4fc8dbb629d4ba51d6f91ed1532cf87adec98f25dd153a75accafafedec16",
        "040c269d6be017dccb15182ac6bfcd9e2a14de019dd587eaf4bdfd353f031101e7" +
          "cca177f8eb362a6e83e7d5e729c0732e1b528879c086f39ba0f31a9661bd34db",
        "bc9f9bbe99f26d0b2260e6456e05a86196a3307ec6663a18bf6ac825736533b2",
        "c2370e1bf813b086dff0d834e74425a06e6390f48f5411900276dcccc5a297ec",
      ),
      Example(
        "" to "",
        "7bf46c454b4c1b25799527d896508afd5fc62ef4ec59db1efb49113063d70cca",
        "8cef65df64bb2d0f83540c53632de911b5b24b3eab6cc74a97609fd659e95473",
        "04a65b367a3f613cf9f0654b1b28a1e3a8a40387956c8ba6063e8658563890f46c" +
          "a1ef6a676598889fc28de2950ab8120b79a5ef1ea4c9f44bc98f585634b46d66",
        "d7a66f64074a84652d8d623a92e20c9675c61cb5b4f6a0063e4648a2fdc02d53",
        "04589f13218822710d98d8b2123a079041052d9941b9cf88c6617ddb2fcc049466" +
          "2eea8ba6b64692dc318250030c6af045cb738bc81ba35b043c3dcb46adf6f58d",
        "dfb4db8d48ae5a675963ea5e6c19d98d4ea028d8e898dad96ea19a80ade95dca",
        "d0f0609d1613138d354f7e95f19fb556bf52d751947241e8c7118df5ef0ae175",
      ),
    )
  }
}
