package dev.inicia.engine;

/**
 * An entry in Windows' list of installed programs (the registry's Uninstall keys, and the
 * signed-in user's MSIX packages).
 *
 * @param displayName    what Settings > Apps shows
 * @param version        DisplayVersion, may be empty
 * @param location       the folder it's installed in (InstallLocation, else the folder of its icon's
 *                       exe), to find its programs running; may be empty
 * @param source         where the entry is: which part of the registry, or a package
 * @param quietUninstall QuietUninstallString: the command that removes it without asking; may be empty
 * @param uninstall      UninstallString: the command Settings runs to remove it; may be empty
 * @param productCode    the Windows Installer product code ({GUID}) when it's an MSI install, else empty
 * @param packageName    the MSIX package's full name (for Remove-AppxPackage), else empty
 */
public record InstalledApp(String displayName, String version, String location, Source source,
                           String quietUninstall, String uninstall, String productCode, String packageName) {

    /** Where an entry was found, which decides who may run its uninstaller. */
    public enum Source {
        /** HKLM: written by an installer that ran as administrator. */
        MACHINE,
        /**
         * The signed-in user's own registry, which any program they run can write: its commands
         * are only ever run as that user, never as administrator.
         */
        USER,
        /** An MSIX package of the signed-in user's. */
        PACKAGE
    }

    public InstalledApp(String displayName, String version) {
        this(displayName, version, "");
    }

    public InstalledApp(String displayName, String version, String location) {
        this(displayName, version, location, Source.MACHINE, "", "", "", "");
    }
}
