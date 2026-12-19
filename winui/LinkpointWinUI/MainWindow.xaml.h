#pragma once

#include <memory>

#include "MainWindow.g.h"
#include "FilamentViewportHost.h"
#include "SessionShellController.h"

namespace winrt::LinkpointWinUI::implementation
{
    struct MainWindow : MainWindowT<MainWindow>
    {
        MainWindow();
        bool IsPriLoaded() const noexcept { return m_priLoaded; }

        void OnGridSelectionChanged(winrt::Windows::Foundation::IInspectable const& sender,
                                    winrt::Microsoft::UI::Xaml::Controls::SelectionChangedEventArgs const& args);
        void OnLoginInputChanged(winrt::Windows::Foundation::IInspectable const& sender,
                                 winrt::Microsoft::UI::Xaml::Controls::TextChangedEventArgs const& args);
        void OnPasswordChanged(winrt::Windows::Foundation::IInspectable const& sender,
                               winrt::Microsoft::UI::Xaml::RoutedEventArgs const& args);
        void OnMfaCodeChanged(winrt::Windows::Foundation::IInspectable const& sender,
                              winrt::Microsoft::UI::Xaml::Controls::TextChangedEventArgs const& args);
        void OnSignInClicked(winrt::Windows::Foundation::IInspectable const& sender,
                             winrt::Microsoft::UI::Xaml::RoutedEventArgs const& args);
        void OnCancelLoginClicked(winrt::Windows::Foundation::IInspectable const& sender,
                                  winrt::Microsoft::UI::Xaml::RoutedEventArgs const& args);
        void OnDisconnectClicked(winrt::Windows::Foundation::IInspectable const& sender,
                                 winrt::Microsoft::UI::Xaml::RoutedEventArgs const& args);

        void OnTabWorldClicked(winrt::Windows::Foundation::IInspectable const& sender,
                               winrt::Microsoft::UI::Xaml::RoutedEventArgs const& args);
        void OnTabChatClicked(winrt::Windows::Foundation::IInspectable const& sender,
                              winrt::Microsoft::UI::Xaml::RoutedEventArgs const& args);
        void OnTabImClicked(winrt::Windows::Foundation::IInspectable const& sender,
                            winrt::Microsoft::UI::Xaml::RoutedEventArgs const& args);
        void OnTabFriendsClicked(winrt::Windows::Foundation::IInspectable const& sender,
                                 winrt::Microsoft::UI::Xaml::RoutedEventArgs const& args);

        void OnSendLocalChatClicked(winrt::Windows::Foundation::IInspectable const& sender,
                                    winrt::Microsoft::UI::Xaml::RoutedEventArgs const& args);
        void OnImPeerChanged(winrt::Windows::Foundation::IInspectable const& sender,
                             winrt::Microsoft::UI::Xaml::Controls::SelectionChangedEventArgs const& args);
        void OnSendImClicked(winrt::Windows::Foundation::IInspectable const& sender,
                             winrt::Microsoft::UI::Xaml::RoutedEventArgs const& args);
        void OnFriendsFilterChanged(winrt::Windows::Foundation::IInspectable const& sender,
                                    winrt::Microsoft::UI::Xaml::Controls::TextChangedEventArgs const& args);

        void OnViewportSizeChanged(winrt::Windows::Foundation::IInspectable const& sender,
                                   winrt::Microsoft::UI::Xaml::SizeChangedEventArgs const& args);
        void OnViewportUnloaded(winrt::Windows::Foundation::IInspectable const& sender,
                                winrt::Microsoft::UI::Xaml::RoutedEventArgs const& args);

      private:
        void InitializeLocalizedLabels();
        void InitializeMigratedState();
        void InitializeViewportHost();
        void SyncRootSurface();
        void RefreshLocalChatList();
        void RefreshImList();
        void RefreshFriendsList();
        void ShowSessionTab(int tabIndex);

        bool m_priLoaded{ false };
        linkpoint::shell::SessionShellController controller_{};
        std::unique_ptr<linkpoint::viewport::FilamentViewportHost> viewportHost_;
        winrt::Microsoft::UI::Dispatching::DispatcherQueueTimer deferredDrainTimer_{ nullptr };
        std::filesystem::path stateFilePath_;
        bool sanitizingMfa_ = false;
    };
}

namespace winrt::LinkpointWinUI::factory_implementation
{
    struct MainWindow : MainWindowT<MainWindow, implementation::MainWindow>
    {
    };
}
