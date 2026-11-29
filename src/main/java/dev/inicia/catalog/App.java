package dev.inicia.catalog;

import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * One app in a catalog.
 *
 * @param id          lowercase id used on the command line and in download names ({@code 7zip})
 * @param name        display name ({@code 7-Zip})
 * @param category    group on the picker page ({@code Utilities})
 * @param description one line for the picker page, may be empty
 * @param homepage    the publisher's page, may be null
 * @param version     the version the installers install; empty when they always fetch the latest,
 *                    in which case an installed copy is left alone rather than upgraded
 * @param detect      matches the app's DisplayName in Windows' list of installed programs
 * @param installers  one per architecture
 * @param note        something to know before installing (a license it accepts, say); may be empty
 * @param requires    ids of apps installed first, because this one needs them
 * @param suite       the family of apps this one belongs to ({@code Vitrina}), shown on the site
 * @param released    when the publisher released this version (YYYY-MM-DD); empty when unknown
 *                    or for a "latest" download
 * @param license     an SPDX license id (GPL-3.0, MIT…) for open source, else Proprietary or
 *                    Subscription; shown on the site and in the picker
 * @param updatesWhileRunning its installer updates it while it's open (Chrome, Slack): inicia
 *                    doesn't ask for it to be closed first
 * @param installTimeout how long its installer may run before it's stopped, when the default
 *                    (30 minutes) is too short: Visual Studio's Build Tools download gigabytes
 */
public record App(String id, String name, String category, String description, String homepage,
                  Optional<String> version, Pattern detect, List<Installer> installers,
                  Optional<String> note, List<String> requires, Optional<String> suite,
                  Optional<java.time.LocalDate> released, Optional<String> license,
                  boolean updatesWhileRunning, Optional<java.time.Duration> installTimeout) {

    public App {
        installers = List.copyOf(installers);
        requires = List.copyOf(requires);
    }

    /** The installer to use on a machine of the given architecture, if any can run there. */
    public Optional<Installer> installerFor(Arch machine) {
        for (Arch candidate : machine.runs()) {
            for (Installer installer : installers) {
                if (installer.arch() == candidate) {
                    return Optional.of(installer);
                }
            }
        }
        return Optional.empty();
    }
}
