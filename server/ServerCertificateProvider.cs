using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;

namespace ViewerMvp.Server;

internal static class ServerCertificateProvider
{
    private const string SubjectName = "CN=Naga-Viewer Local Server";
    private const string ServerAuthenticationOid = "1.3.6.1.5.5.7.3.1";

    public static X509Certificate2 GetOrCreate()
    {
        using var store = new X509Store(StoreName.My, StoreLocation.CurrentUser);
        store.Open(OpenFlags.ReadWrite);

        var existing = store.Certificates
            .OfType<X509Certificate2>()
            .Where(certificate =>
                string.Equals(certificate.Subject, SubjectName, StringComparison.OrdinalIgnoreCase) &&
                certificate.HasPrivateKey &&
                certificate.NotAfter.ToUniversalTime() > DateTime.UtcNow.AddDays(30))
            .OrderByDescending(certificate => certificate.NotAfter)
            .FirstOrDefault();
        if (existing is not null) return existing;

        using var key = RSA.Create(2048);
        var request = new CertificateRequest(
            SubjectName,
            key,
            HashAlgorithmName.SHA256,
            RSASignaturePadding.Pkcs1);
        request.CertificateExtensions.Add(new X509BasicConstraintsExtension(false, false, 0, true));
        request.CertificateExtensions.Add(new X509KeyUsageExtension(
            X509KeyUsageFlags.DigitalSignature | X509KeyUsageFlags.KeyEncipherment,
            critical: true));
        var usages = new OidCollection { new(ServerAuthenticationOid) };
        request.CertificateExtensions.Add(new X509EnhancedKeyUsageExtension(usages, critical: false));

        var subjectAlternativeNames = new SubjectAlternativeNameBuilder();
        subjectAlternativeNames.AddDnsName(Environment.MachineName);
        foreach (var address in SharingServer.GetLocalIpv4Addresses())
            subjectAlternativeNames.AddIpAddress(address);
        request.CertificateExtensions.Add(subjectAlternativeNames.Build());

        using var generated = request.CreateSelfSigned(
            DateTimeOffset.UtcNow.AddMinutes(-5),
            DateTimeOffset.UtcNow.AddYears(5));
        var exportedCertificate = generated.Export(X509ContentType.Pfx);
        try
        {
            var persisted = X509CertificateLoader.LoadPkcs12(
                exportedCertificate,
                password: null,
                X509KeyStorageFlags.PersistKeySet | X509KeyStorageFlags.UserKeySet);
            try
            {
                store.Add(persisted);
                return persisted;
            }
            catch
            {
                persisted.Dispose();
                throw;
            }
        }
        finally
        {
            CryptographicOperations.ZeroMemory(exportedCertificate);
        }
    }

    public static string GetSha256Fingerprint(X509Certificate2 certificate) =>
        Convert.ToHexString(SHA256.HashData(certificate.RawData));
}
