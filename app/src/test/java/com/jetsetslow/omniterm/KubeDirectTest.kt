package com.jetsetslow.omniterm

import com.google.common.truth.Truth.assertThat
import com.jetsetslow.omniterm.data.Kube
import com.jetsetslow.omniterm.data.KubeApi
import com.jetsetslow.omniterm.data.KubeApiTooLarge
import com.jetsetslow.omniterm.data.KubeClusterEntity
import com.jetsetslow.omniterm.data.KubeConfigFile
import com.jetsetslow.omniterm.data.KubeContextConfig
import com.jetsetslow.omniterm.data.KubeExecSession
import com.jetsetslow.omniterm.data.KubeHealth
import com.jetsetslow.omniterm.data.KubePem
import com.jetsetslow.omniterm.data.kubeClustersFromImport
import com.jetsetslow.omniterm.data.kubeLabelSelector
import com.jetsetslow.omniterm.ui.awaitKubeClusterIn
import com.squareup.moshi.Moshi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.bouncycastle.asn1.ASN1ObjectIdentifier
import org.bouncycastle.asn1.pkcs.PrivateKeyInfo
import org.bouncycastle.util.encoders.Base64
import org.junit.Assert.assertThrows
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.interfaces.ECPrivateKey
import java.security.spec.ECGenParameterSpec

class KubeDirectTest {
    private fun b64(text: String) = Base64.toBase64String(text.toByteArray())

    /** A kubeconfig as kubectl writes one: lists at their key's indentation, {} for empty maps. */
    private val kubectlStyle = """
        apiVersion: v1
        clusters:
        - cluster:
            certificate-authority-data: ${b64("test-ca")}
            server: https://192.168.1.10:6443
          name: lab
        # A cluster reached through a cloud CLI.
        - cluster:
            server: https://eks.example.com
          name: eks
        - cluster:
            certificate-authority: /home/me/.minikube/ca.crt
            server: https://192.168.49.2:8443
          name: minikube
        contexts:
        - context:
            cluster: lab
            namespace: shop
            user: lab-admin
          name: lab
        - context:
            cluster: eks
            user: eks-user
          name: "prod: eu"
        - context:
            cluster: minikube
            user: minikube
          name: minikube
        - name: ghost
          context:
            cluster: nowhere
            user: lab-admin
        current-context: lab
        kind: Config
        preferences: {}
        users:
        - name: lab-admin
          user:
            client-certificate-data: ${b64("test-cert")}
            client-key-data: ${b64("test-key")}
        - name: eks-user
          user:
            exec:
              apiVersion: client.authentication.k8s.io/v1beta1
              command: aws
              args: ["eks", "get-token"]
        - name: minikube
          user:
            client-certificate: /home/me/.minikube/profiles/minikube/client.crt
            client-key: /home/me/.minikube/profiles/minikube/client.key
    """.trimIndent()

    @Test
    fun aKubectlWrittenConfigGivesEachContextOrWhyItCannotBeUsed() {
        val contexts = KubeConfigFile.parse(kubectlStyle)
        assertThat(contexts.map { it.name }).containsExactly("lab", "prod: eu", "minikube", "ghost").inOrder()

        val lab = contexts[0]
        assertThat(lab.unsupported).isNull()
        assertThat(lab.server).isEqualTo("https://192.168.1.10:6443")
        assertThat(lab.caPem).isEqualTo("test-ca")
        assertThat(lab.clientCertPem).isEqualTo("test-cert")
        assertThat(lab.clientKeyPem).isEqualTo("test-key")
        assertThat(lab.namespace).isEqualTo("shop")

        assertThat(contexts[1].unsupported).contains("from a program")
        assertThat(contexts[2].unsupported).contains("kubectl config view --raw --flatten")
        assertThat(contexts[3].unsupported).contains("a cluster the file does not define")
    }

    @Test
    fun tokensJsonAndUnsafeOrPlainClustersAreRead() {
        val json = """
            {"apiVersion":"v1","kind":"Config",
             "clusters":[{"name":"c","cluster":{"server":"https://k.example.com:443"}},
                         {"name":"insecure","cluster":{"server":"https://10.0.0.9:6443","insecure-skip-tls-verify":true}},
                         {"name":"plain","cluster":{"server":"http://10.0.0.9:8080"}}],
             "users":[{"name":"sa","user":{"token":"abc.def"}}],
             "contexts":[{"name":"ci","context":{"cluster":"c","user":"sa"}},
                         {"name":"skip","context":{"cluster":"insecure","user":"sa"}},
                         {"name":"http","context":{"cluster":"plain","user":"sa"}}]}
        """.trimIndent()
        val contexts = KubeConfigFile.parse(json)
        assertThat(contexts[0].unsupported).isNull()
        assertThat(contexts[0].token).isEqualTo("abc.def")
        // No CA in the config: the phone's own trusted CAs check the cluster.
        assertThat(contexts[0].caPem).isNull()
        assertThat(contexts[1].unsupported).contains("skips checking the cluster's certificate")
        assertThat(contexts[2].unsupported).contains("HTTPS only")
    }

    @Test
    fun quotedScalarsCommentsAndLiteralBlocksParse() {
        val yaml = """
            # written by hand
            clusters:
              - name: 'it''s'
                cluster:
                  server: "https://10.0.0.1:6443"   # the API
            users:
              - name: u
                user:
                  token: |
                    line-token
            contexts:
              - name: home
                context: {cluster: "ignored"}
              - name: real
                context:
                  cluster: it's
                  user: u
        """.trimIndent()
        val contexts = KubeConfigFile.parse(yaml)
        val real = contexts.single { it.name == "real" }
        assertThat(real.server).isEqualTo("https://10.0.0.1:6443")
        assertThat(real.token).isEqualTo("line-token")
        assertThat(real.unsupported).isNull()
        // A flow map other than {} is not read; that context just has no cluster.
        assertThat(contexts.single { it.name == "home" }.unsupported).isNotNull()
    }

    @Test
    fun filesThatAreNoKubeconfigSaySo() {
        assertThrows(KubeConfigFile.Invalid::class.java) { KubeConfigFile.parse("just some text") }
        assertThrows(KubeConfigFile.Invalid::class.java) { KubeConfigFile.parse("clusters: []\ncontexts: []\n") }
        assertThrows(KubeConfigFile.Invalid::class.java) { KubeConfigFile.parse("contexts:\n\t- name: x\n") }
        assertThrows(KubeConfigFile.Invalid::class.java) { KubeConfigFile.parse("{not json") }
    }

    /** One cluster, user and context around [clusters]/[users]/[contexts], for the duplicate tests. */
    private fun kubeconfig(clusters: String, users: String, contexts: String) =
        "clusters:\n$clusters\nusers:\n$users\ncontexts:\n$contexts\n"

    private val oneCluster = """
        - cluster:
            server: https://a.example.com:6443
          name: lab
    """.trimIndent()
    private val oneUser = """
        - name: admin
          user:
            token: t
    """.trimIndent()
    private val oneContext = """
        - context:
            cluster: lab
            user: admin
          name: lab
    """.trimIndent()

    @Test
    fun aNameListedTwiceIsRefusedAndNamed() {
        // Resolution and the import dialog both key by name: a second "lab" would silently
        // collapse two different clusters (or users, or contexts) into one.
        val dupCluster = assertThrows(KubeConfigFile.Invalid::class.java) {
            KubeConfigFile.parse(kubeconfig("$oneCluster\n$oneCluster", oneUser, oneContext))
        }
        assertThat(dupCluster.message).contains("lab")

        val dupUser = assertThrows(KubeConfigFile.Invalid::class.java) {
            KubeConfigFile.parse(kubeconfig(oneCluster, "$oneUser\n$oneUser", oneContext))
        }
        assertThat(dupUser.message).contains("admin")

        val dupContext = assertThrows(KubeConfigFile.Invalid::class.java) {
            KubeConfigFile.parse(kubeconfig(oneCluster, oneUser, "$oneContext\n$oneContext"))
        }
        assertThat(dupContext.message).contains("lab")
    }

    /** Parses [text] on a thread with a deliberately small stack, returning what it threw, if anything. */
    private fun parseOnSmallStack(text: String): Throwable? {
        var thrown: Throwable? = null
        var parsed = false
        val thread = Thread(
            null,
            {
                try {
                    KubeConfigFile.parse(text)
                    parsed = true
                } catch (t: Throwable) {
                    thrown = t
                }
            },
            "deep-kubeconfig",
            128L * 1024,
        )
        thread.start()
        thread.join(10_000)
        assertThat(thread.isAlive).isFalse()
        assertThat(parsed).isFalse()
        return thrown
    }

    @Test
    fun deeplyNestedFilesAreRefusedInsteadOfOverflowingTheStack() {
        // The picker catches Exception only, so a StackOverflowError here would crash the app:
        // both parsers must stop at their depth cap and say so as Invalid, on any stack.
        val deepYaml = (0 until 1_000).joinToString("\n") { " ".repeat(it * 2) + "a:" }
        assertThat(parseOnSmallStack(deepYaml)).isInstanceOf(KubeConfigFile.Invalid::class.java)

        val deepJson = "{\"a\":".repeat(1_000) + "1" + "}".repeat(1_000)
        assertThat(parseOnSmallStack(deepJson)).isInstanceOf(KubeConfigFile.Invalid::class.java)
    }

    @Test
    fun anAddressWithASpaceIsNotAUsableClusterAddress() {
        // "https://exa mple.com" passes the old prefix test and only fails inside the HTTP stack.
        val withSpace = """
            - cluster:
                server: https://exa mple.com:6443
              name: lab
        """.trimIndent()
        val contexts = KubeConfigFile.parse(kubeconfig(withSpace, oneUser, oneContext))
        assertThat(contexts.single().unsupported).contains("not a valid cluster address")

        assertThat(KubeConfigFile.isValidServerAddress("https://10.0.0.1:6443")).isTrue()
        assertThat(KubeConfigFile.isValidServerAddress("https://k.example.com")).isTrue()
        assertThat(KubeConfigFile.isValidServerAddress("http://10.0.0.1:8080")).isTrue()
        assertThat(KubeConfigFile.isValidServerAddress("http://10.0.0.1:8080", requireHttps = true)).isFalse()
        assertThat(KubeConfigFile.isValidServerAddress("https://exa mple.com:6443")).isFalse()
        assertThat(KubeConfigFile.isValidServerAddress(" https://k.example.com:6443 ")).isTrue()
        assertThat(KubeConfigFile.isValidServerAddress("https://")).isFalse()
        assertThat(KubeConfigFile.isValidServerAddress("ftp://k.example.com")).isFalse()
        assertThat(KubeConfigFile.isValidServerAddress("k.example.com:6443")).isFalse()
    }

    @Test
    fun awaitKubeClusterWaitsForTheRowHoweverLateTheFlowListsIt() = runBlocking {
        // The seam behind saveKubeClusters: the row is waited for without a timeout, because
        // setting the tab's source before the flow lists it made the next load drop the source
        // and fall back to the host's kubectl without a word.
        val clusters = MutableStateFlow<List<KubeClusterEntity>>(emptyList())
        val row = KubeClusterEntity(id = 7, name = "lab", server = "https://10.0.0.1:6443", namespace = "shop")
        val awaiting = async { awaitKubeClusterIn(clusters, 7) }
        delay(50)
        assertThat(awaiting.isCompleted).isFalse()
        clusters.value = listOf(row)
        assertThat(withTimeout(5_000) { awaiting.await() }).isEqualTo(row)
    }

    @Test
    fun awaitKubeClusterBoundedGivesUpInsteadOfHangingWhenTheRowNeverLists() = runBlocking {
        // The save path uses the bounded wait: a row deleted under the save (or a wedged
        // flow) must end in null — source left unset, said plainly — not in a hang.
        val clusters = MutableStateFlow<List<KubeClusterEntity>>(emptyList())
        val started = System.nanoTime()
        val result = com.jetsetslow.omniterm.ui.awaitKubeClusterInBounded(clusters, 7, timeoutMs = 150)
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertThat(result).isNull()
        assertThat(elapsedMs).isLessThan(5_000)
        // And it still confirms promptly when the row does list within the bound.
        val row = KubeClusterEntity(id = 7, name = "lab", server = "https://10.0.0.1:6443", namespace = "shop")
        clusters.value = listOf(row)
        assertThat(com.jetsetslow.omniterm.ui.awaitKubeClusterInBounded(clusters, 7, timeoutMs = 150)).isEqualTo(row)
    }

    @Test
    fun aContextWithNothingUnsupportedStillParsesBesideTheNewChecks() {
        val contexts = KubeConfigFile.parse(kubeconfig(oneCluster, oneUser, oneContext))
        assertThat(contexts.single().unsupported).isNull()
        assertThat(contexts.single().server).isEqualTo("https://a.example.com:6443")
    }

    private fun pem(type: String, der: ByteArray) =
        pemBegin(type) + "\n" + Base64.toBase64String(der).chunked(64).joinToString("\n") + "\n" + pemEnd(type) + "\n"

    @Test
    fun privateKeysReadInEachEncodingKubeconfigsUse() {
        val rsa = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair().private
        val rsaPkcs1 = PrivateKeyInfo.getInstance(rsa.encoded).parsePrivateKey().toASN1Primitive().encoded
        assertThat(KubePem.privateKey(pem("PRIVATE KEY", rsa.encoded)).encoded).isEqualTo(rsa.encoded)
        assertThat(KubePem.privateKey(pem("RSA PRIVATE KEY", rsaPkcs1)).encoded).isEqualTo(rsa.encoded)

        val ec = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair().private as ECPrivateKey
        // What k3s and openssl write: SEC 1, with the curve named inside the key, after its parameters.
        val sec1 = org.bouncycastle.asn1.sec.ECPrivateKey(256, ec.s, ASN1ObjectIdentifier("1.2.840.10045.3.1.7")).encoded
        val read = KubePem.privateKey(pem("EC PARAMETERS", ASN1ObjectIdentifier("1.2.840.10045.3.1.7").encoded) + pem("EC PRIVATE KEY", sec1))
        assertThat((read as ECPrivateKey).s).isEqualTo(ec.s)

        assertThrows(IllegalArgumentException::class.java) { KubePem.privateKey(pem("ENCRYPTED PRIVATE KEY", byteArrayOf(1))) }
        assertThrows(IllegalArgumentException::class.java) { KubePem.privateKey("no key here") }
    }

    @Test
    fun aClusterWithItsOwnCaBuildsAClient() {
        assertThat(KubePem.certificates(TEST_CA).single().subjectX500Principal.name).isEqualTo("CN=omniterm-test-ca")
        KubeApi(KubeClusterEntity(name = "lab", server = "https://10.0.0.1:6443", caPem = TEST_CA, token = "t"), tunnelId = null)
        assertThrows(IllegalArgumentException::class.java) { KubePem.certificates("not a certificate") }
    }

    private val json = Moshi.Builder().build().adapter(Any::class.java)

    @Test
    fun apiObjectsGiveTheRowsKubectlsJsonpathPrints() {
        val pod = json.fromJson(
            """
            {"metadata":{"namespace":"shop","name":"web-1","creationTimestamp":"2026-11-01T10:00:00Z"},
             "spec":{"nodeName":"n1","containers":[{"name":"web"},{"name":"log"}]},
             "status":{"phase":"Running","podIP":"10.42.0.9","startTime":"2026-11-01T10:00:01Z",
               "containerStatuses":[{"name":"web","ready":true,"restartCount":2,"state":{"running":{}}},
                                    {"name":"log","ready":false,"restartCount":5,"state":{"waiting":{"reason":"CrashLoopBackOff"}}}]}}
            """.trimIndent(),
        )
        val row = KubeApi.podRow(pod)
        assertThat(row).containsExactly(
            "shop", "web-1", "Running", "", "", "n1", "10.42.0.9", "2026-11-01T10:00:01Z", "2026-11-01T10:00:00Z",
            "web log", "true false", "2 5", "CrashLoopBackOff", "", "",
        ).inOrder()
        val parsed = Kube.podFromRow(row)!!
        assertThat(parsed.status).isEqualTo("CrashLoopBackOff")
        assertThat(parsed.restarts).isEqualTo(7)
        assertThat(parsed.health).isEqualTo(KubeHealth.Failed)

        val service = json.fromJson(
            """{"metadata":{"namespace":"shop","name":"web","creationTimestamp":"2026-11-01T10:00:00Z"},
                "spec":{"type":"NodePort","clusterIP":"10.43.1.2","ports":[{"port":80,"nodePort":30080,"protocol":"TCP"},{"port":9090,"protocol":"TCP"}]}}""",
        )
        assertThat(Kube.serviceFromRow(KubeApi.serviceRow(service))!!.ports).containsExactly("80:30080/TCP", "9090/TCP").inOrder()

        val node = json.fromJson(
            """{"metadata":{"name":"n1","creationTimestamp":"2026-10-01T00:00:00Z","labels":{"node-role.kubernetes.io/control-plane":"true"}},
                "spec":{"unschedulable":true},
                "status":{"conditions":[{"type":"MemoryPressure","status":"False"},{"type":"Ready","status":"True"}],
                  "addresses":[{"type":"Hostname","address":"n1"},{"type":"InternalIP","address":"192.168.1.10"}],
                  "nodeInfo":{"kubeletVersion":"v1.31.0","osImage":"Debian"},"allocatable":{"cpu":"4","memory":"8Gi"}}}""",
        )
        val parsedNode = Kube.nodeFromRow(KubeApi.nodeRow(node))!!
        assertThat(parsedNode.roles).containsExactly("control-plane")
        assertThat(parsedNode.internalIp).isEqualTo("192.168.1.10")
        assertThat(parsedNode.schedulable).isFalse()
        assertThat(parsedNode.memory).isEqualTo("8 GiB")

        val deployment = json.fromJson(
            """{"metadata":{"namespace":"shop","name":"web","creationTimestamp":"2026-11-01T10:00:00Z"},
                "spec":{"template":{"spec":{"containers":[{"image":"nginx:alpine"}]}}},"status":{}}""",
        )
        val parsedDeployment = Kube.deploymentFromRow(KubeApi.deploymentRow(deployment))!!
        // No replica count means one, and no status yet means none ready.
        assertThat(parsedDeployment.desired).isEqualTo(1)
        assertThat(parsedDeployment.ready).isEqualTo(0)
    }

    @Test
    fun aShellsExitIsSaidPlainly() {
        assertThat(KubeExecSession.exitReason("""{"metadata":{},"status":"Success"}""")).isNull()
        assertThat(
            KubeExecSession.exitReason(
                """{"metadata":{},"status":"Failure","message":"command terminated with non-zero exit code: error executing command [sh -c x], exit code 3",
                    "reason":"NonZeroExitCode","details":{"causes":[{"reason":"ExitCode","message":"3"}]}}""",
            ),
        ).isEqualTo("The shell in the pod exited with status 3")
        assertThat(KubeExecSession.exitReason("""{"status":"Failure","message":"container not found"}""")).isEqualTo("container not found")
    }

    @Test
    fun paginationStopsWhenTheContinueTokenDoesNotAdvance() {
        runBlocking {
            val stuck: suspend (String?) -> Pair<List<Any?>, String?> = { token ->
                listOf<Any?>("item") to (token ?: "page-2")
            }
            val thrown = assertThrows(KubeApiTooLarge::class.java) {
                runBlocking { KubeApi.collectPages(fetchPage = stuck) }
            }
            assertThat(thrown.message).contains("did not advance")
        }
    }

    @Test
    fun paginationIsBoundedByPagesAndItems() {
        runBlocking {
        // More pages than the cap: each page advances, so only the page bound can stop it.
        var page = 0
        val manyPages: suspend (String?) -> Pair<List<Any?>, String?> = {
            page++
            listOf<Any?>("item-$page") to "page-$page"
        }
        assertThrows(KubeApiTooLarge::class.java) {
            runBlocking { KubeApi.collectPages(maxPages = 3, maxItems = 1_000, fetchPage = manyPages) }
        }
        assertThat(page).isEqualTo(3)

        // One huge page: the item bound stops it however few the pages.
        val huge: suspend (String?) -> Pair<List<Any?>, String?> = { _ ->
            (1..50).map { it as Any? } to null
        }
        assertThrows(KubeApiTooLarge::class.java) {
            runBlocking { KubeApi.collectPages(maxPages = 20, maxItems = 10, fetchPage = huge) }
        }
        }
    }

    @Test
    fun paginationCollectsEveryPageInOrder() = runBlocking {
        val pages = mapOf<String?, Pair<List<Any?>, String?>>(
            null to (listOf<Any?>("a", "b") to "p2"),
            "p2" to (listOf<Any?>("c") to "p3"),
            "p3" to (listOf<Any?>("d", "e") to null),
        )
        assertThat(KubeApi.collectPages { token -> pages.getValue(token) })
            .containsExactly("a", "b", "c", "d", "e").inOrder()
    }

    @Test
    fun aBodyLargerThanTheCapIsRefusedInsteadOfBuffered() {
        val big = okio.Buffer().writeUtf8("x".repeat(2_000))
        assertThrows(KubeApiTooLarge::class.java) { KubeApi.readLimited(big, 1_024) }
        val small = okio.Buffer().writeUtf8("hello")
        assertThat(KubeApi.readLimited(small, 1_024).toString(Charsets.UTF_8)).isEqualTo("hello")
        // Exactly at the cap is still read whole.
        val atCap = okio.Buffer().writeUtf8("y".repeat(1_024))
        assertThat(KubeApi.readLimited(atCap, 1_024).size).isEqualTo(1_024)
    }

    /**
     * Importing a kubeconfig again updates the saved cluster of that context name in place, keeping
     * its id (so its open tabs) and its tunnel, instead of saving a second row (OB-12).
     */
    @Test
    fun importingASavedContextAgainUpdatesItInPlace() {
        fun context(name: String, server: String, token: String) =
            KubeContextConfig(name, server, caPem = null, clientCertPem = null, clientKeyPem = null, token = token, namespace = "shop", unsupported = null)
        val saved = listOf(
            KubeClusterEntity(id = 4, name = "lab", server = "https://10.0.0.1:6443", token = "old", tunnelId = 2),
            KubeClusterEntity(id = 5, name = "edge", server = "https://10.0.0.9:6443", token = "e"),
        )

        val rows = kubeClustersFromImport(
            saved,
            listOf(context("lab", "https://10.0.0.7:6443", "new"), context("staging", "https://10.0.0.8:6443", "s")),
        )

        assertThat(rows).containsExactly(
            KubeClusterEntity(id = 4, name = "lab", server = "https://10.0.0.7:6443", token = "new", namespace = "shop", tunnelId = 2),
            KubeClusterEntity(id = 0, name = "staging", server = "https://10.0.0.8:6443", token = "s", namespace = "shop"),
        ).inOrder()

        // A tunnel picked in the import is saved with each of them, in place of the one it had.
        assertThat(kubeClustersFromImport(saved, listOf(context("lab", "https://10.0.0.7:6443", "new"), context("staging", "https://10.0.0.8:6443", "s")), tunnelId = 9).map { it.tunnelId })
            .containsExactly(9, 9)

        // Two saved under one name (from before this rule): the one at the same address is updated.
        val twins = saved + KubeClusterEntity(id = 6, name = "lab", server = "https://10.0.0.7:6443", token = "x")
        assertThat(kubeClustersFromImport(twins, listOf(context("lab", "https://10.0.0.7:6443", "new"))).single().id).isEqualTo(6)
    }

    /**
     * The pod selector of a deployment as the API expresses it: a matchExpressions-only one must
     * not read as empty, because an empty labelSelector lists every pod in the namespace.
     */
    @Test
    fun aDeploymentsPodSelectorIsReadFromLabelsAndExpressions() {
        val both = json.fromJson(
            """{"matchLabels":{"app":"api"},"matchExpressions":[{"key":"tier","operator":"In","values":["backend","edge"]},{"key":"debug","operator":"DoesNotExist"}]}""",
        )
        assertThat(kubeLabelSelector(both)).isEqualTo("app=api,tier in (backend,edge),!debug")
        assertThat(
            kubeLabelSelector(json.fromJson("""{"matchExpressions":[{"key":"tier","operator":"Exists"}]}""")),
        ).isEqualTo("tier")
        assertThat(kubeLabelSelector(json.fromJson("""{}"""))).isEmpty()
    }

    private companion object {
        /** A self-signed CA certificate made for this test; its private key was never kept. */
        val TEST_CA = """
            -----BEGIN CERTIFICATE-----
            MIIBjTCCATOgAwIBAgIUeGs1QE7Hwbp0SY95KTLTmAUdmWcwCgYIKoZIzj0EAwIw
            GzEZMBcGA1UEAwwQb21uaXRlcm0tdGVzdC1jYTAgFw0yNjExMDIxNTA3NDVaGA8y
            MTI2MTAwOTE1MDc0NVowGzEZMBcGA1UEAwwQb21uaXRlcm0tdGVzdC1jYTBZMBMG
            ByqGSM49AgEGCCqGSM49AwEHA0IABGIIqpf80+Z7qPhKlHJzywWeTrtB4b0Wa8gn
            YpMlp6mb7zvYRgHcOZAAGtq0yXRJCJbsMDpTjKDkJTptIcV2zNSjUzBRMB0GA1Ud
            DgQWBBRDBsl6qkFHgg0fmkOcTgos+f6b/zAfBgNVHSMEGDAWgBRDBsl6qkFHgg0f
            mkOcTgos+f6b/zAPBgNVHRMBAf8EBTADAQH/MAoGCCqGSM49BAMCA0gAMEUCIQCj
            7QSpyxlk7a6bXY9Oz3mx9hIOYVXv5SLkOqLd6DKMmQIgXvAUr/JmowZ/dXS3lCcl
            3TTjcxzPH/VlFRtEEP25i8o=
            -----END CERTIFICATE-----
        """.trimIndent()
    }
}
