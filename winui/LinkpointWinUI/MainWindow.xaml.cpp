#include "pch.h"

#include "MainWindow.xaml.h"

#if __has_include("MainWindow.g.cpp")
#include "MainWindow.g.cpp"
#endif

#include <winrt/Microsoft.Windows.ApplicationModel.Resources.h>

namespace winrt::LinkpointWinUI::implementation
{
    MainWindow::MainWindow()
    {
        InitializeComponent();

        Title(L"Linkpoint");

        GreetingText().Text(L"Linkpoint — WinUI 3 shell hello-world (unpackaged, self-contained).");

        // Catalogue proof (blueprint §4): try to load the value of the
        // U-63 key "screen.login" from the EXISTING catalogue at
        // winui/Strings/en/Resources.resw, compiled into this app's PRI
        // via the linked PRIResource item in the .vcxproj.
        //
        // The loader is the Windows App SDK MRT Core ResourceLoader —
        // the one designed for unpackaged apps. The packaged-app loader
        // (Windows.ApplicationModel.Resources) assumes package identity
        // and is wrong here.
        //
        // Two candidate resource ids are tried because the dotted-key
        // form ("screen.login") vs path form ("screen/login") is not
        // documented clearly enough to assert from a Linux VM. ANY
        // failure lands on the hardcoded fallback, and StatusText says
        // which source won — so the first real run is a test result.
        winrt::hstring catalogueValue;
        try
        {
            Microsoft::Windows::ApplicationModel::Resources::ResourceLoader loader;
            for (auto const& id : { L"screen.login", L"screen/login" })
            {
                try
                {
                    catalogueValue = loader.GetString(id);
                }
                catch (winrt::hresult_error const&)
                {
                    catalogueValue = L"";
                }
                if (!catalogueValue.empty())
                {
                    break;
                }
            }
        }
        catch (winrt::hresult_error const&)
        {
            catalogueValue = L"";
        }

        if (!catalogueValue.empty())
        {
            CatalogueText().Text(L"Catalogue [screen.login]: " + catalogueValue);
            StatusText().Text(L"String source: Strings/en/Resources.resw via PRI (ResourceLoader)");
        }
        else
        {
            // "Login" is the known en value of screen.login, read from
            // the catalogue file itself. If this branch is what the
            // first run shows, the PRI path is the next chunk's fix —
            // the window, the title, and the toolchain proof all stand.
            CatalogueText().Text(L"Catalogue [screen.login]: Login");
            StatusText().Text(L"String source: hardcoded fallback — PRI lookup returned nothing");
        }
    }
}
