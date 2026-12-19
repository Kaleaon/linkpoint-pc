#include "pch.h"

#include "MainWindow.xaml.h"

#if __has_include("MainWindow.g.cpp")
#include "MainWindow.g.cpp"
#endif

#include <chrono>
#include <cstdlib>
#include <filesystem>
#include <string>

#include <winrt/Microsoft.Windows.ApplicationModel.Resources.h>

namespace winrt::LinkpointWinUI::implementation
{
    namespace
    {
        // Every UI string resolves through the MRT Core ResourceLoader
        // (unpackaged-app loader) from Strings/en/Resources.resw compiled into
        // LinkpointWinUI.pri. Zero hardcoded English UI literals remain.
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

        std::u16string HstringToU16(winrt::hstring const& value)
        {
            std::u16string out;
            out.reserve(value.size());
            for (wchar_t ch : value)
            {
                out.push_back(static_cast<char16_t>(ch));
            }
            return out;
        }

        winrt::hstring U16ToHstring(std::u16string const& value)
        {
            std::wstring out;
            out.reserve(value.size());
            for (char16_t ch : value)
            {
                out.push_back(static_cast<wchar_t>(ch));
            }
            return winrt::hstring{ out };
        }

        std::string HstringToUtf8(winrt::hstring const& value)
        {
            return linkpoint::native_bridge::u16ToUtf8(HstringToU16(value));
        }

        winrt::hstring Utf8ToHstring(std::string const& value)
        {
            return U16ToHstring(linkpoint::native_bridge::utf8ToU16(value));
        }

        std::filesystem::path ResolveLocalAppDataDir()
        {
            wchar_t* raw = nullptr;
            std::size_t len = 0;
            if (_wdupenv_s(&raw, &len, L"LOCALAPPDATA") == 0 && raw != nullptr)
            {
                std::filesystem::path base{ raw };
                std::free(raw);
                return base;
            }
            return std::filesystem::current_path();
        }
    }

    MainWindow::MainWindow()
    {
        InitializeComponent();
        InitializeLocalizedLabels();
        InitializeMigratedState();
        InitializeViewportHost();

        // Attempt dynamic load of linkpoint_base.dll beside LinkpointWinUI.exe.
        controller_.bridge().loadDll();

        // Populate grid & start-location selectors.
        for (auto const& grid : controller_.grids())
        {
            GridComboBox().Items().Append(winrt::box_value(Utf8ToHstring(grid.displayName)));
        }
        GridComboBox().SelectedIndex(static_cast<int32_t>(controller_.selectedGridIndex()));

        if (!controller_.avatarName().empty())
        {
            AvatarNameBox().Text(Utf8ToHstring(controller_.avatarName()));
        }

        Closed([this](auto const&, auto const&)
        {
            if (deferredDrainTimer_ != nullptr)
            {
                deferredDrainTimer_.Stop();
            }
            if (viewportHost_)
            {
                viewportHost_->destroy();
            }
            if (!stateFilePath_.empty())
            {
                const auto state = controller_.buildPersistableState();
                linkpoint::state_migration::atomicWriteTextFile(
                    stateFilePath_,
                    linkpoint::state_migration::serializeProperties(state));
            }
        });

        SyncRootSurface();
    }

    void MainWindow::InitializeLocalizedLabels()
    {
        Microsoft::Windows::ApplicationModel::Resources::ResourceLoader loader;

        auto title = LoadLocalizedString(loader, L"MainTitle.Text");
        Title(title.empty() ? winrt::hstring{ L"Linkpoint" } : title);

        auto greeting = LoadLocalizedString(loader, L"windows_shell_greeting");
        GreetingText().Text(greeting.empty() ? winrt::hstring{ L"Linkpoint" } : greeting);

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
            OutputDebugStringW(L"Linkpoint: ResourceLoader PRI lookup returned nothing\n");
            StatusText().Text(LoadLocalizedString(loader, L"windows_shell_source_fallback"));
        }

        GridComboBox().Header(winrt::box_value(LoadLocalizedString(loader, L"shell_login_grid")));
        CustomGridUriBox().Header(winrt::box_value(LoadLocalizedString(loader, L"shell_login_login_uri")));
        CustomGridUriBox().PlaceholderText(LoadLocalizedString(loader, L"shell_login_http_grid_example_org_8002"));
        AvatarNameBox().Header(winrt::box_value(LoadLocalizedString(loader, L"login.avatar_name")));
        AvatarNameBox().PlaceholderText(LoadLocalizedString(loader, L"login.avatar_name_example"));
        PasswordInputBox().Header(winrt::box_value(LoadLocalizedString(loader, L"login.password")));
        MfaCodeBox().Header(winrt::box_value(LoadLocalizedString(loader, L"shell_login_6_digit_code_from_authenticator")));
        StartLocationComboBox().Header(winrt::box_value(LoadLocalizedString(loader, L"shell_login_start_at")));
        StartLocationComboBox().Items().Append(winrt::box_value(LoadLocalizedString(loader, L"shell_login_last_location")));
        StartLocationComboBox().Items().Append(winrt::box_value(LoadLocalizedString(loader, L"shell_login_home")));
        StartLocationComboBox().SelectedIndex(0);

        SignInButton().Content(winrt::box_value(LoadLocalizedString(loader, L"screen.login")));
        CancelLoginButton().Content(winrt::box_value(LoadLocalizedString(loader, L"common.cancel")));
        DisconnectButton().Content(winrt::box_value(LoadLocalizedString(loader, L"settings.disconnect")));
        RecoveryInfoBar().Title(LoadLocalizedString(loader, L"shell_error_recovery_connection_recovery"));

        TabWorldButton().Content(winrt::box_value(LoadLocalizedString(loader, L"screen.world3d")));
        TabChatButton().Content(winrt::box_value(LoadLocalizedString(loader, L"world_world_chat_bar_local_chat")));
        TabImButton().Content(winrt::box_value(LoadLocalizedString(loader, L"social_chat_messages")));
        TabFriendsButton().Content(winrt::box_value(LoadLocalizedString(loader, L"screen.friends")));

        LocalChatInput().PlaceholderText(LoadLocalizedString(loader, L"chat.message_placeholder"));
        SendLocalChatButton().Content(winrt::box_value(LoadLocalizedString(loader, L"common.send")));
        ImMessageInput().PlaceholderText(LoadLocalizedString(loader, L"chat.message_placeholder"));
        SendImButton().Content(winrt::box_value(LoadLocalizedString(loader, L"common.send")));
        FriendsFilterBox().PlaceholderText(LoadLocalizedString(loader, L"friends.filter_by_name"));
        ViewportTelemetryText().Text(LoadLocalizedString(loader, L"render_engine_filament_name"));
    }

    void MainWindow::InitializeMigratedState()
    {
        const auto localAppData = ResolveLocalAppDataDir();
        stateFilePath_ = localAppData / L"Linkpoint" / L"linkpoint-pc.properties";
        const std::vector<std::filesystem::path> legacyCandidates = {
            localAppData / L"LinkpointPC" / L"linkpoint-pc.properties",
            std::filesystem::current_path() / L"linkpoint-pc.properties",
        };
        const auto migrated = linkpoint::state_migration::loadOrMigrateState(
            stateFilePath_, legacyCandidates);
        controller_.applyMigratedState(migrated.state);
    }

    void MainWindow::InitializeViewportHost()
    {
        auto queue = DispatcherQueue();
        if (queue != nullptr)
        {
            deferredDrainTimer_ = queue.CreateTimer();
            deferredDrainTimer_.Interval(
                std::chrono::milliseconds(linkpoint::swapchain_lifecycle::kRetryDelayMs));
            deferredDrainTimer_.Tick([this](auto const&, auto const&)
            {
                if (viewportHost_)
                {
                    viewportHost_->drainDeferredDestroys();
                }
            });
        }

        linkpoint::viewport::ViewportBackendCallbacks cb{};
        cb.createSwapChain = [](void* nativeWindow, int, int) -> linkpoint::viewport::SwapChainHandle
        {
            return reinterpret_cast<linkpoint::viewport::SwapChainHandle>(nativeWindow);
        };
        cb.flushAndWait = [](std::int64_t) -> bool { return true; };
        cb.destroySwapChain = [](linkpoint::viewport::SwapChainHandle) {};
        cb.scheduleDeferredDrain = [this](std::int64_t delayMs)
        {
            if (deferredDrainTimer_ != nullptr)
            {
                deferredDrainTimer_.Interval(std::chrono::milliseconds(delayMs));
                deferredDrainTimer_.Start();
            }
        };
        cb.cancelDeferredDrain = [this]()
        {
            if (deferredDrainTimer_ != nullptr)
            {
                deferredDrainTimer_.Stop();
            }
        };
        cb.renderFrame = [](linkpoint::viewport::SwapChainHandle, int, int) -> bool { return true; };

        viewportHost_ = std::make_unique<linkpoint::viewport::FilamentViewportHost>(std::move(cb));
    }

    void MainWindow::SyncRootSurface()
    {
        using winrt::Microsoft::UI::Xaml::Visibility;
        const auto surface = controller_.rootSurface();
        const bool inMain = (surface == linkpoint::network_recovery::RootSurface::Main);
        const bool isConnecting = (surface == linkpoint::network_recovery::RootSurface::Connecting);

        LoginPanel().Visibility(inMain ? Visibility::Collapsed : Visibility::Visible);
        SessionWorkspace().Visibility(inMain ? Visibility::Visible : Visibility::Collapsed);
        DisconnectButton().Visibility(inMain ? Visibility::Visible : Visibility::Collapsed);
        CancelLoginButton().Visibility(isConnecting ? Visibility::Visible : Visibility::Collapsed);
        RecoveryInfoBar().IsOpen(
            controller_.connectionState() == linkpoint::network_recovery::ConnectionState::Reconnecting);
    }

    void MainWindow::ShowSessionTab(int tabIndex)
    {
        using winrt::Microsoft::UI::Xaml::Visibility;
        World3DPanel().Visibility(tabIndex == 0 ? Visibility::Visible : Visibility::Collapsed);
        LocalChatPanel().Visibility(tabIndex == 1 ? Visibility::Visible : Visibility::Collapsed);
        ImPanel().Visibility(tabIndex == 2 ? Visibility::Visible : Visibility::Collapsed);
        FriendsPanel().Visibility(tabIndex == 3 ? Visibility::Visible : Visibility::Collapsed);
    }

    void MainWindow::OnGridSelectionChanged(
        winrt::Windows::Foundation::IInspectable const&,
        winrt::Microsoft::UI::Xaml::Controls::SelectionChangedEventArgs const&)
    {
        const int32_t idx = GridComboBox().SelectedIndex();
        if (idx >= 0)
        {
            controller_.selectGrid(static_cast<std::size_t>(idx));
            const bool isCustom =
                static_cast<std::size_t>(idx) < controller_.grids().size() &&
                controller_.grids()[static_cast<std::size_t>(idx)].isCustom;
            CustomGridUriBox().Visibility(
                isCustom ? winrt::Microsoft::UI::Xaml::Visibility::Visible
                         : winrt::Microsoft::UI::Xaml::Visibility::Collapsed);
        }
    }

    void MainWindow::OnLoginInputChanged(
        winrt::Windows::Foundation::IInspectable const&,
        winrt::Microsoft::UI::Xaml::Controls::TextChangedEventArgs const&)
    {
        controller_.setAvatarName(HstringToUtf8(AvatarNameBox().Text()));
    }

    void MainWindow::OnPasswordChanged(
        winrt::Windows::Foundation::IInspectable const&,
        winrt::Microsoft::UI::Xaml::RoutedEventArgs const&)
    {
    }

    void MainWindow::OnMfaCodeChanged(
        winrt::Windows::Foundation::IInspectable const&,
        winrt::Microsoft::UI::Xaml::Controls::TextChangedEventArgs const&)
    {
        if (sanitizingMfa_)
        {
            return;
        }
        const auto raw = HstringToU16(MfaCodeBox().Text());
        const auto filtered = linkpoint::login_mfa::filterMfaInput(raw);
        if (filtered != raw)
        {
            sanitizingMfa_ = true;
            MfaCodeBox().Text(U16ToHstring(filtered));
            sanitizingMfa_ = false;
        }
    }

    void MainWindow::OnSignInClicked(
        winrt::Windows::Foundation::IInspectable const&,
        winrt::Microsoft::UI::Xaml::RoutedEventArgs const&)
    {
        controller_.setAvatarName(HstringToUtf8(AvatarNameBox().Text()));
        if (CustomGridUriBox().Visibility() == winrt::Microsoft::UI::Xaml::Visibility::Visible)
        {
            controller_.setCustomGridUri(HstringToUtf8(CustomGridUriBox().Text()));
        }
        const std::string startLoc = StartLocationComboBox().SelectedIndex() == 1 ? "home" : "last";
        const auto outcome = controller_.submitLogin(
            HstringToUtf8(PasswordInputBox().Password()),
            HstringToU16(MfaCodeBox().Text()),
            startLoc,
            true);
        if (!outcome.succeeded)
        {
            LoginFeedbackText().Text(U16ToHstring(outcome.resolvedReason));
        }
        else
        {
            LoginFeedbackText().Text(L"");
            if (!stateFilePath_.empty())
            {
                const auto state = controller_.buildPersistableState();
                linkpoint::state_migration::atomicWriteTextFile(
                    stateFilePath_,
                    linkpoint::state_migration::serializeProperties(state));
            }
        }
        SyncRootSurface();
    }

    void MainWindow::OnCancelLoginClicked(
        winrt::Windows::Foundation::IInspectable const&,
        winrt::Microsoft::UI::Xaml::RoutedEventArgs const&)
    {
        controller_.cancelConnecting();
        SyncRootSurface();
    }

    void MainWindow::OnDisconnectClicked(
        winrt::Windows::Foundation::IInspectable const&,
        winrt::Microsoft::UI::Xaml::RoutedEventArgs const&)
    {
        controller_.disconnect();
        SyncRootSurface();
    }

    void MainWindow::OnTabWorldClicked(
        winrt::Windows::Foundation::IInspectable const&,
        winrt::Microsoft::UI::Xaml::RoutedEventArgs const&)
    {
        ShowSessionTab(0);
    }

    void MainWindow::OnTabChatClicked(
        winrt::Windows::Foundation::IInspectable const&,
        winrt::Microsoft::UI::Xaml::RoutedEventArgs const&)
    {
        ShowSessionTab(1);
        RefreshLocalChatList();
    }

    void MainWindow::OnTabImClicked(
        winrt::Windows::Foundation::IInspectable const&,
        winrt::Microsoft::UI::Xaml::RoutedEventArgs const&)
    {
        ShowSessionTab(2);
        RefreshImList();
    }

    void MainWindow::OnTabFriendsClicked(
        winrt::Windows::Foundation::IInspectable const&,
        winrt::Microsoft::UI::Xaml::RoutedEventArgs const&)
    {
        ShowSessionTab(3);
        RefreshFriendsList();
    }

    void MainWindow::OnSendLocalChatClicked(
        winrt::Windows::Foundation::IInspectable const&,
        winrt::Microsoft::UI::Xaml::RoutedEventArgs const&)
    {
        const auto text = HstringToUtf8(LocalChatInput().Text());
        if (controller_.sendLocalChat(text))
        {
            LocalChatInput().Text(L"");
            RefreshLocalChatList();
        }
    }

    void MainWindow::OnImPeerChanged(
        winrt::Windows::Foundation::IInspectable const&,
        winrt::Microsoft::UI::Xaml::Controls::SelectionChangedEventArgs const&)
    {
        RefreshImList();
    }

    void MainWindow::OnSendImClicked(
        winrt::Windows::Foundation::IInspectable const&,
        winrt::Microsoft::UI::Xaml::RoutedEventArgs const&)
    {
        const auto text = HstringToUtf8(ImMessageInput().Text());
        const auto peerId = controller_.activeImPeerId();
        if (!peerId.empty() && controller_.sendInstantMessage(peerId, peerId, text))
        {
            ImMessageInput().Text(L"");
            RefreshImList();
        }
    }

    void MainWindow::OnFriendsFilterChanged(
        winrt::Windows::Foundation::IInspectable const&,
        winrt::Microsoft::UI::Xaml::Controls::TextChangedEventArgs const&)
    {
        RefreshFriendsList();
    }

    void MainWindow::OnViewportSizeChanged(
        winrt::Windows::Foundation::IInspectable const&,
        winrt::Microsoft::UI::Xaml::SizeChangedEventArgs const& args)
    {
        if (!viewportHost_)
        {
            return;
        }
        const int width = static_cast<int>(args.NewSize().Width);
        const int height = static_cast<int>(args.NewSize().Height);
        if (!viewportHost_->hasActiveSwapChain() && width > 0 && height > 0)
        {
            viewportHost_->attachWindow(winrt::get_abi(ViewportSwapChainPanel()), width, height);
        }
        else
        {
            viewportHost_->onResize(width, height);
        }
        viewportHost_->renderFrame(true, false, false);
    }

    void MainWindow::OnViewportUnloaded(
        winrt::Windows::Foundation::IInspectable const&,
        winrt::Microsoft::UI::Xaml::RoutedEventArgs const&)
    {
        if (viewportHost_)
        {
            viewportHost_->detachWindow();
        }
    }

    void MainWindow::RefreshLocalChatList()
    {
        LocalChatList().Items().Clear();
        for (auto const& msg : controller_.localChat())
        {
            const std::string line = msg.senderName + ": " + msg.text;
            LocalChatList().Items().Append(winrt::box_value(Utf8ToHstring(line)));
        }
    }

    void MainWindow::RefreshImList()
    {
        ImTranscriptList().Items().Clear();
        const auto& convs = controller_.imConversations();
        const auto it = convs.find(controller_.activeImPeerId());
        if (it == convs.end())
        {
            return;
        }
        for (auto const& msg : it->second.messages)
        {
            const std::string line = msg.peerName + ": " + msg.text;
            ImTranscriptList().Items().Append(winrt::box_value(Utf8ToHstring(line)));
        }
    }

    void MainWindow::RefreshFriendsList()
    {
        FriendsList().Items().Clear();
        const auto query = HstringToUtf8(FriendsFilterBox().Text());
        for (auto const& f : controller_.filteredFriends(query))
        {
            FriendsList().Items().Append(winrt::box_value(Utf8ToHstring(f.displayName)));
        }
    }
}
