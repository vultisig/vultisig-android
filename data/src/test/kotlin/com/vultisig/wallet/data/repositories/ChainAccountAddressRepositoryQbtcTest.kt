package com.vultisig.wallet.data.repositories

import com.vultisig.wallet.data.crypto.QbtcHelper
import com.vultisig.wallet.data.models.Chain
import com.vultisig.wallet.data.models.Vault
import io.mockk.mockk
import kotlin.test.assertFailsWith
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * QBTC accepts only ML-DSA-65 account keys, so a vault without one must get no QBTC address rather
 * than one derived from an ML-DSA-44 key that nothing can sign for.
 */
class ChainAccountAddressRepositoryQbtcTest {

    private val repository = ChainAccountAddressRepositoryImpl(solanaApi = mockk())

    @Test
    fun `an ML-DSA-65 key derives the QBTC address`() = runTest {
        val (address, pubKey) = repository.getAddress(Chain.Qbtc, vault(MLDSA65_PUB_KEY))

        assertEquals(QbtcHelper.deriveAddress(MLDSA65_PUB_KEY), address)
        assertEquals(MLDSA65_PUB_KEY, pubKey)
    }

    @Test
    fun `an ML-DSA-44 key derives no QBTC address`() = runTest {
        assertFailsWith<IllegalArgumentException> {
            repository.getAddress(Chain.Qbtc, vault(MLDSA44_PUB_KEY))
        }
    }

    @Test
    fun `a vault without an ML-DSA key derives no QBTC address`() = runTest {
        assertFailsWith<IllegalArgumentException> { repository.getAddress(Chain.Qbtc, vault("")) }
    }

    private fun vault(pubKeyMLDSA: String) =
        Vault(id = "vault-id", name = "Vault", pubKeyMLDSA = pubKeyMLDSA)

    private companion object {
        val MLDSA65_PUB_KEY = "ab".repeat(1952)
        val MLDSA44_PUB_KEY = "cd".repeat(1312)
    }
}
