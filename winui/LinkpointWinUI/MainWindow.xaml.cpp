
#include "pch.h"

#include "MainWindow.xaml.h"

#if __has_include("MainWindow.g.cpp")
#include "MainWindow.g.cpp"
#endif

#include <string>

#include <winrt/Microsoft.Windows.ApplicationModel.Resources.h>

namespace winrt::LinkpointWinUI::implementation
{
    namespace
    {
        // Mirror cycle 458 (457B call-site migration): every UI
        // string in this window resolves through the MRT Core
        // ResourceLoader (the unpackaged-app loader; the packaged
        // Windows.ApplicationModel.Resources loader assumes package
        // identity and is wrong here) from Strings/en/Resources.resw,
        // compiled into the PRI via the linked PRIResource item.
        // That catalogue merges the U-63 base keys (346 dotted) and
        // the PR #115 app-shell keys (738 snake_case + plural
        // .one/.other pairs) as distinct key spaces — see
        // winui/generate_resw.py and LocalizationCatalogPolicy.h.
        // The title TextBlock resolves declaratively via x:Uid
        // (MainTitle.Text); the rest resolve here. No hardcoded
        // English UI literals remain (sweep.py loc458 coverage scan,
        // >= 95% analogue of Android's UiLocalizationCoverageTest).
        //
        // Two candidate resource ids are tried per key because the
        // dotted-key form ("screen.login") vs path form
        // ("screen/login") is not documented clearly enough to
        // assert from a Linux VM. An empty result means the PRI
        // path failed; the status line then shows the localized
        // fallback-source string if IT loads, and a debug-output
        // diagnostic either way — so the first real run is a test
        // result. UNVERIFIED-ON-WINDOWS until Joe runs it.
        winrt::hstring LoadLocalizedString(
            Microsoft::Windows::ApplicationModel::Resources::ResourceLoader const& loader,
            winrt::hstring const& key)
        {
            std::wstring dotted{ key };
            std::wstring slashed = dotted;
            for (auto& c : slashed)
            {
                if (c == L'.')
                {
                    c = L'/';
                }
            }
            for (auto const& id : { winrt::hstring{ dotted }, winrt::hstring{ slashed } })
            {
                try
                {
                    auto value = loader.GetString(id);
                    if (!value.empty())
                    {
                        return value;
                    }
                }
                catch (winrt::hresult_error const&)
                {
                }
            }
            return L"";
        }

        // ResourceLoader.GetString does no argument formatting;
        // catalogue format args are {0}-style (converted from
        // Android %1$s by generate_resw.py) and substituted here.
        winrt::hstring FormatLocalizedString(winrt::hstring const& pattern,
                                             winrt::hstring const& arg0)
        {
            std::wstring text{ pattern };
            auto pos = text.find(L"{0}");
            if (pos != std::wstring::npos)
            {
                text.replace(pos, 3, std::wstring{ arg0 });
            }
            return winrt::hstring{ text };
        }
    }

    MainWindow::MainWindow()
    {
        InitializeComponent();

        Microsoft::Windows::ApplicationModel::Resources::ResourceLoader loader;

        auto title = LoadLocalizedString(loader, L"MainTitle.Text");
        Title(title.empty() ? winrt::hstring{ L"Linkpoint" } : title);

        auto greeting = LoadLocalizedString(loader, L"windows_shell_greeting");
        GreetingText().Text(greeting.empty() ? winrt::hstring{ L"Linkpoint" } : greeting);

        // Catalogue proof (blueprint §4): the U-63 key
        // "screen.login" from the existing base catalogue.
        auto catalogueValue = LoadLocalizedString(loader, L"screen.login");
        m_priLoaded = !catalogueValue.empty();

        if (m_priLoaded)
        {
            auto label = LoadLocalizedString(loader, L"windows_shell_catalogue_label");
            CatalogueText().Text(FormatLocalizedString(label, catalogueValue));
            StatusText().Text(LoadLocalizedString(loader, L"windows_shell_source_pri"));
        }
        else
        {
            // PRI lookup returned nothing: the window and title
            // stand, the catalogue line stays empty, and the PRI
            // path is the next chunk's fix.
            OutputDebugStringW(L"Linkpoint: ResourceLoader PRI lookup returned nothing\n");
            StatusText().Text(LoadLocalizedString(loader, L"windows_shell_source_fallback"));
        }
    }
}
